package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.runtime.test.CapturingDispatcher
import app.simplecloud.serverhost.runtime.test.CapturingNatsSender
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.KeyPair
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SharedKeyPeerSyncTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `background synchronization retries controller reconciliation`() = runTest {
        val gateway = controllerWithKey(sharedKeyPair).apply {
            getEncryptionKeyHandler = { error("controller unavailable") }
        }
        val keyPath = tempDir.resolve("shared-private.key")
        keyPath.writeText(SharedKeyCrypto.encodePrivateKeyPem(sharedKeyPair.private))
        val manager = SharedKeyManager.load(gateway, keyPath)
        val peerSync = SharedKeyPeerSync(
            networkId = NETWORK_ID,
            serverhostId = "serverhost-1",
            natsSender = CapturingNatsSender(),
            sharedKeyManager = manager,
            retryDelay = 1.seconds,
            coroutineDispatcher = StandardTestDispatcher(testScheduler),
        )
        var synchronizationNotifications = 0
        peerSync.onSynchronized {
            synchronizationNotifications++
        }

        peerSync.start()
        runCurrent()
        assertEquals(1, gateway.getEncryptionKeyCalls)
        assertEquals(0, synchronizationNotifications)

        gateway.getEncryptionKeyHandler = { encryptionKeyOf(sharedKeyPair) }
        advanceTimeBy(1.seconds.inWholeMilliseconds)
        runCurrent()
        assertEquals(2, gateway.getEncryptionKeyCalls)
        assertEquals(1, synchronizationNotifications)

        peerSync.stop()
    }

    @Test
    fun `key holder responds with a private key encrypted for the requester`() = runTest {
        val holder = startHolder()
        val requesterKeyPair = SharedKeyCrypto.generateKeyPair()
        val request = KeyRequest(
            requesterServerhostId = "requester",
            ephemeralPublicKeyPem = SharedKeyCrypto.encodePublicKeyPem(requesterKeyPair.public),
            sharedKeyFingerprint = canonicalFingerprint,
        )

        val response = holder.answer(request)

        val decryptedPrivateKey = String(
            SharedKeyCrypto.decrypt(
                requesterKeyPair.private,
                checkNotNull(response.encryptedPrivateKey),
                canonicalFingerprint.toByteArray(),
            ),
        )
        assertEquals(holder.manager.privateKeyPem(), decryptedPrivateKey)
        assertEquals(canonicalFingerprint, response.sharedKeyFingerprint)
        holder.peerSync.stop()
    }

    @Test
    fun `key holder refuses a request for another key`() = runTest {
        val holder = startHolder()
        val request = KeyRequest(
            requesterServerhostId = "requester",
            ephemeralPublicKeyPem = SharedKeyCrypto.encodePublicKeyPem(sharedKeyPair.public),
            sharedKeyFingerprint = SharedKeyCrypto.fingerprint(otherKeyPair.public),
        )

        val response = holder.answer(request)

        assertEquals(null, response.encryptedPrivateKey)
        assertEquals("Fingerprint mismatch: this serverhost holds ${canonicalFingerprint.take(12)}", response.error)
        holder.peerSync.stop()
    }

    @Test
    fun `key holder subscribes again on every connection refresh`() = runTest {
        val holder = startHolder()
        val refreshedDispatcher = CapturingDispatcher()

        holder.peerSync.onConnectionRefresh(refreshedDispatcher.dispatcher)

        assertEquals(setOf(REQUEST_SUBJECT), holder.dispatcher.subscriptions())
        assertEquals(setOf(REQUEST_SUBJECT), refreshedDispatcher.subscriptions())
        holder.peerSync.stop()
    }

    @Test
    fun `requester adopts and saves the key a holder sends, then serves requests itself`() = runTest {
        val holder = startHolder()
        val requester = startRequester { subject, data -> holder.reply(subject, data) }
        val notifications = mutableListOf<Unit>()
        requester.peerSync.onSynchronized { notifications += Unit }
        requester.peerSync.onConnectionRefresh(requester.dispatcher.dispatcher)
        assertEquals(emptySet(), requester.dispatcher.subscriptions())

        runCurrent()

        val sentRequest = gson.fromJson(String(requester.nats.requests().single().data), KeyRequest::class.java)
        assertEquals("requester", sentRequest.requesterServerhostId)
        assertEquals(canonicalFingerprint, sentRequest.sharedKeyFingerprint)
        assertEquals(SharedKeyManager.Status.READY, requester.manager.status)
        assertEquals(holder.manager.privateKeyPem(), requester.keyPath.readText())
        assertEquals(setOf(REQUEST_SUBJECT), requester.dispatcher.subscriptions())
        assertEquals(1, notifications.size)
        requester.peerSync.stop()
        holder.peerSync.stop()
    }

    @Test
    fun `requester rejects an error reply`() = runTest {
        val reply = KeyResponse(error = "This serverhost does not hold the shared key")

        assertRequesterRejects(reply, "Shared key request failed: This serverhost does not hold the shared key")
    }

    @Test
    fun `requester rejects an empty reply`() = runTest {
        assertRequesterRejects(KeyResponse(), "Shared key request failed: empty response")
    }

    @Test
    fun `requester rejects a reply for another key`() = runTest {
        val reply = KeyResponse(
            encryptedPrivateKey = "envelope",
            sharedKeyFingerprint = SharedKeyCrypto.fingerprint(otherKeyPair.public),
        )

        assertRequesterRejects(reply, "Shared key request failed: fingerprint mismatch")
    }

    @Test
    fun `requester keeps its ephemeral key across retries`() = runTest {
        val rejection = gson.toJson(KeyResponse(error = "no key here")).toByteArray()
        val requester = startRequester { _, _ -> rejection }
        requester.peerSync.start()

        runCurrent()
        advanceTimeBy(RETRY_DELAY.inWholeMilliseconds)
        runCurrent()

        val sentRequests = requester.nats.requests().map { request ->
            gson.fromJson(String(request.data), KeyRequest::class.java)
        }
        assertEquals(2, sentRequests.size)
        assertEquals(sentRequests[0].ephemeralPublicKeyPem, sentRequests[1].ephemeralPublicKeyPem)
        requester.peerSync.stop()
    }

    private suspend fun TestScope.assertRequesterRejects(reply: KeyResponse, expectedWarning: String) {
        val replyData = gson.toJson(reply).toByteArray()
        val requester = startRequester { _, _ -> replyData }
        val warnings = startRecordingWarnings(SharedKeyPeerSync::class.java)

        warnings.use {
            requester.peerSync.start()
            runCurrent()
        }

        assertTrue(expectedWarning in warnings.messages, "warnings: ${warnings.messages}")
        assertEquals(SharedKeyManager.Status.AWAITING_PEER, requester.manager.status)
        assertFalse(requester.manager.hasPrivateKey())
        assertFalse(requester.keyPath.exists())
        requester.peerSync.stop()
    }

    private suspend fun startHolder(): Peer {
        val keyPath = tempDir.resolve("holder.key")
        val manager = readySharedKeyManager(keyPath, sharedKeyPair)
        val nats = CapturingNatsSender()
        val dispatcher = CapturingDispatcher()
        val peerSync = SharedKeyPeerSync(
            networkId = NETWORK_ID,
            serverhostId = "holder",
            natsSender = nats,
            sharedKeyManager = manager,
        )
        peerSync.onConnectionRefresh(dispatcher.dispatcher)
        return Peer(keyPath, manager, nats, dispatcher, peerSync)
    }

    private suspend fun TestScope.startRequester(answerRequest: (String, ByteArray) -> ByteArray): Peer {
        val keyPath = tempDir.resolve("requester.key")
        val manager = SharedKeyManager.load(controllerWithKey(sharedKeyPair), keyPath)
        assertEquals(SharedKeyManager.Status.AWAITING_PEER, manager.synchronizeWithController("requester"))
        val nats = CapturingNatsSender(answerRequest)
        val peerSync = SharedKeyPeerSync(
            networkId = NETWORK_ID,
            serverhostId = "requester",
            natsSender = nats,
            sharedKeyManager = manager,
            retryDelay = RETRY_DELAY,
            coroutineDispatcher = StandardTestDispatcher(testScheduler),
        )
        return Peer(keyPath, manager, nats, CapturingDispatcher(), peerSync)
    }

    private class Peer(
        val keyPath: Path,
        val manager: SharedKeyManager,
        val nats: CapturingNatsSender,
        val dispatcher: CapturingDispatcher,
        val peerSync: SharedKeyPeerSync,
    ) {
        // Delivers a request to this peer's responder and returns the reply it published.
        fun reply(subject: String, data: ByteArray): ByteArray {
            dispatcher.dispatch(subject, data, replyTo = "reply.subject")
            return nats.published().last().data
        }

        fun answer(request: KeyRequest): KeyResponse {
            val replyData = reply(REQUEST_SUBJECT, gson.toJson(request).toByteArray())
            return gson.fromJson(String(replyData), KeyResponse::class.java)
        }
    }

    private data class KeyRequest(
        @SerializedName("requester_serverhost_id") val requesterServerhostId: String,
        @SerializedName("ephemeral_public_key_pem") val ephemeralPublicKeyPem: String,
        @SerializedName("shared_key_fingerprint") val sharedKeyFingerprint: String,
    )

    private data class KeyResponse(
        @SerializedName("encrypted_private_key") val encryptedPrivateKey: String? = null,
        @SerializedName("shared_key_fingerprint") val sharedKeyFingerprint: String? = null,
        @SerializedName("error") val error: String? = null,
    )

    companion object {
        private const val NETWORK_ID = "network-1"
        private const val REQUEST_SUBJECT = "$NETWORK_ID.internal.serverhost.shared-key.request"
        private val RETRY_DELAY = 1.seconds
        private val gson = Gson()
        private val sharedKeyPair: KeyPair by lazy(SharedKeyCrypto::generateKeyPair)
        private val otherKeyPair: KeyPair by lazy(SharedKeyCrypto::generateKeyPair)
        private val canonicalFingerprint: String by lazy { SharedKeyCrypto.fingerprint(sharedKeyPair.public) }
    }
}
