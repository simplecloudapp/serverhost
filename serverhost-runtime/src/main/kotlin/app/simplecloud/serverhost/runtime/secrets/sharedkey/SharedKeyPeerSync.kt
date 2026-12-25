package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.runtime.nats.NatsSender
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import io.nats.client.Dispatcher
import io.nats.client.Message
import kotlinx.coroutines.*
import kotlinx.coroutines.future.await
import org.apache.logging.log4j.LogManager
import java.security.KeyPair
import java.security.PrivateKey
import java.security.PublicKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Synchronizes the shared private key between the serverhosts of a network over NATS.
 *
 * A serverhost that needs the key generates an *ephemeral* RSA keypair and publishes a request. Serverhosts holding
 * the shared key subscribe with a shared queue group, so exactly one of them answers: it envelope-encrypts the shared
 * private key against the requester's ephemeral public key. Only the holder of the ephemeral private key can open that
 * reply, and the requester verifies the received key against the canonical fingerprint registered with the controller
 * before adopting it.
 *
 * The key leaves a serverhost only encrypted for the requester, so passive listeners on NATS, the controller included,
 * can't read it. Anyone with the network password can request it, and every server has that password, so plugins are
 * trusted with it like everything else on the server.
 */
class SharedKeyPeerSync(
    private val networkId: String,
    private val serverhostId: String,
    private val natsSender: NatsSender,
    private val sharedKeyManager: SharedKeyManager,
    private val retryDelay: Duration = RETRY_DELAY,
    private val requestTimeout: Duration = REQUEST_TIMEOUT,
    coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    companion object {
        private const val HOLDER_QUEUE_GROUP = "shared-key-holders"
        private val REQUEST_TIMEOUT = 10.seconds
        private val RETRY_DELAY = 15.seconds
    }

    private val logger = LogManager.getLogger(SharedKeyPeerSync::class.java)
    private val gson = Gson()
    private val scope = CoroutineScope(SupervisorJob() + coroutineDispatcher)
    private val requestSubject = "$networkId.internal.serverhost.shared-key.request"
    private val synchronizationListeners = CopyOnWriteArrayList<() -> Unit>()

    // Both are read and written only in @Synchronized methods; they are atomics because the style guide allows no var.
    private val responder = AtomicReference<Responder?>(null)
    private val syncJob = AtomicReference<Job?>(null)

    /** Starts background recovery while controller reconciliation or peer synchronization is pending. */
    fun start() {
        ensureSynchronizationRunning()
    }

    fun onSynchronized(listener: () -> Unit) {
        synchronizationListeners.add(listener)
    }

    /**
     * Called from the NATS connection callback: dispatchers do not survive a
     * full reconnect, so the responder must be re-registered on every refresh.
     */
    @Synchronized
    fun onConnectionRefresh(dispatcher: Dispatcher) {
        responder.set(Responder(dispatcher, subscribed = false))
        if (sharedKeyManager.status == SharedKeyManager.Status.READY) {
            registerResponder()
        }
        ensureSynchronizationRunning()
    }

    fun stop() {
        scope.cancel()
    }

    // Without a connection yet, onConnectionRefresh registers the responder once there is one.
    @Synchronized
    private fun registerResponder() {
        val current = responder.get()
        val needsSubscription = current != null && !current.subscribed
        if (needsSubscription) {
            current.dispatcher.subscribe(requestSubject, HOLDER_QUEUE_GROUP, ::answerKeyRequest)
            responder.set(current.copy(subscribed = true))
            logger.info("Serving shared key requests from peer serverhosts")
        }
    }

    private fun answerKeyRequest(message: Message) {
        try {
            handleKeyRequest(message)
        } catch (e: Exception) {
            logger.error("Failed to answer a shared key request", e)
        }
    }

    private fun handleKeyRequest(message: Message) {
        val replyTo = message.replyTo ?: return
        val request = parseKeyRequest(message)
        respond(replyTo, createKeyResponse(request))
    }

    private fun parseKeyRequest(message: Message): SharedKeyRequestMessage {
        val json = String(message.data, Charsets.UTF_8)
        return gson.fromJson(json, SharedKeyRequestMessage::class.java)
    }

    private fun createKeyResponse(request: SharedKeyRequestMessage): SharedKeyResponseMessage {
        val sharedKey = shareablePrivateKey()
        if (sharedKey == null) {
            return SharedKeyResponseMessage(error = "This serverhost does not hold the shared key")
        }

        val requesterExpectsAnotherKey = request.sharedKeyFingerprint != sharedKey.fingerprint
        if (requesterExpectsAnotherKey) {
            return SharedKeyResponseMessage(
                error = "Fingerprint mismatch: this serverhost holds ${sharedKey.fingerprint.take(12)}",
            )
        }

        return createEncryptedKeyResponse(request, sharedKey.privateKeyPem, sharedKey.fingerprint)
    }

    private fun shareablePrivateKey(): ShareablePrivateKey? {
        val privateKeyPem = sharedKeyManager.privateKeyPem() ?: return null
        val fingerprint = sharedKeyManager.canonicalFingerprint ?: return null
        return ShareablePrivateKey(privateKeyPem, fingerprint)
    }

    private fun createEncryptedKeyResponse(
        request: SharedKeyRequestMessage,
        privateKeyPem: String,
        canonicalFingerprint: String,
    ): SharedKeyResponseMessage {
        val ephemeralPublicKey = SharedKeyCrypto.parsePublicKeyPem(request.ephemeralPublicKeyPem)
        val encryptedPrivateKey = SharedKeyCrypto.encrypt(
            ephemeralPublicKey,
            privateKeyPem.toByteArray(Charsets.UTF_8),
            canonicalFingerprint.toByteArray(Charsets.UTF_8),
        )

        logger.info(
            "Sending the shared private key, encrypted for the requester's ephemeral key, to the peer that names " +
                "itself {}",
            request.requesterServerhostId,
        )
        return SharedKeyResponseMessage(encryptedPrivateKey, canonicalFingerprint)
    }

    private fun respond(replyTo: String, response: SharedKeyResponseMessage) {
        natsSender.publish(replyTo, gson.toJson(response).toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    private fun ensureSynchronizationRunning() {
        if (synchronizationIsCompleteOrRunning()) {
            return
        }
        syncJob.set(scope.launch { synchronizeUntilReady() })
    }

    private fun synchronizationIsCompleteOrRunning(): Boolean =
        sharedKeyManager.status == SharedKeyManager.Status.READY || syncJob.get()?.isActive == true

    // One ephemeral keypair serves every request of a loop: generating a 4096-bit RSA keypair takes long, and without
    // a peer online the loop retries every retryDelay. It is generated only once a peer has to be asked.
    private suspend fun synchronizeUntilReady() {
        val ephemeralKeyPair = lazy(SharedKeyCrypto::generateKeyPair)
        while (scope.isActive && sharedKeyManager.status != SharedKeyManager.Status.READY) {
            if (synchronizeOnce(ephemeralKeyPair)) {
                registerResponder()
                notifySynchronizationListeners()
                return
            }
            waitBeforeRetry()
        }
    }

    private fun notifySynchronizationListeners() {
        for (listener in synchronizationListeners) {
            try {
                listener()
            } catch (error: Exception) {
                logger.error("Shared key synchronization listener failed", error)
            }
        }
    }

    private suspend fun synchronizeOnce(ephemeralKeyPair: Lazy<KeyPair>): Boolean {
        return when (synchronizeWithControllerIfPending()) {
            SharedKeyManager.Status.READY -> true
            SharedKeyManager.Status.AWAITING_PEER -> requestKeyFromPeer(ephemeralKeyPair.value)
            SharedKeyManager.Status.CONTROLLER_SYNC_PENDING -> false
        }
    }

    private suspend fun waitBeforeRetry() {
        logger.info("Shared private key not synchronized yet, retrying in {}...", retryDelay)
        delay(retryDelay)
    }

    private suspend fun synchronizeWithControllerIfPending(): SharedKeyManager.Status {
        if (sharedKeyManager.status == SharedKeyManager.Status.CONTROLLER_SYNC_PENDING) {
            return sharedKeyManager.synchronizeWithController(serverhostId)
        }
        return sharedKeyManager.status
    }

    private suspend fun requestKeyFromPeer(ephemeralKeyPair: KeyPair): Boolean {
        return try {
            requestKeyFromPeerOrThrow(ephemeralKeyPair)
        } catch (e: Exception) {
            logger.warn("Shared key peer sync attempt failed: {}", e.message)
            false
        }
    }

    private suspend fun requestKeyFromPeerOrThrow(ephemeralKeyPair: KeyPair): Boolean {
        val canonicalFingerprint = sharedKeyManager.canonicalFingerprint ?: return false
        val request = createKeyRequest(ephemeralKeyPair.public, canonicalFingerprint)
        val response = sendKeyRequest(request)
        val rejectionReason = rejectionReason(response, canonicalFingerprint)
        if (rejectionReason != null) {
            logger.warn("Shared key request failed: {}", rejectionReason)
            return false
        }

        val privateKeyPem = decryptPrivateKey(response, ephemeralKeyPair.private, canonicalFingerprint)
        return sharedKeyManager.adoptPrivateKeyPem(privateKeyPem)
    }

    private fun createKeyRequest(
        ephemeralPublicKey: PublicKey,
        canonicalFingerprint: String,
    ): SharedKeyRequestMessage {
        return SharedKeyRequestMessage(
            requesterServerhostId = serverhostId,
            ephemeralPublicKeyPem = SharedKeyCrypto.encodePublicKeyPem(ephemeralPublicKey),
            sharedKeyFingerprint = canonicalFingerprint,
        )
    }

    private suspend fun sendKeyRequest(request: SharedKeyRequestMessage): SharedKeyResponseMessage {
        val reply = withTimeout(requestTimeout) {
            natsSender.request(requestSubject, gson.toJson(request).toByteArray(Charsets.UTF_8)).await()
        }
        val json = String(reply.data, Charsets.UTF_8)
        return gson.fromJson(json, SharedKeyResponseMessage::class.java)
    }

    private fun rejectionReason(
        response: SharedKeyResponseMessage,
        canonicalFingerprint: String,
    ): String? {
        if (response.error != null) {
            return response.error
        }
        if (response.encryptedPrivateKey == null) {
            return "empty response"
        }
        if (response.sharedKeyFingerprint != canonicalFingerprint) {
            return "fingerprint mismatch"
        }
        return null
    }

    private fun decryptPrivateKey(
        response: SharedKeyResponseMessage,
        ephemeralPrivateKey: PrivateKey,
        canonicalFingerprint: String,
    ): String {
        val encryptedPrivateKey = checkNotNull(response.encryptedPrivateKey)
        val decrypted = SharedKeyCrypto.decrypt(
            ephemeralPrivateKey,
            encryptedPrivateKey,
            canonicalFingerprint.toByteArray(Charsets.UTF_8),
        )
        return String(decrypted, Charsets.UTF_8)
    }

    private data class SharedKeyRequestMessage(
        @SerializedName("requester_serverhost_id") val requesterServerhostId: String,
        @SerializedName("ephemeral_public_key_pem") val ephemeralPublicKeyPem: String,
        @SerializedName("shared_key_fingerprint") val sharedKeyFingerprint: String,
    )

    private data class SharedKeyResponseMessage(
        @SerializedName("encrypted_private_key") val encryptedPrivateKey: String? = null,
        @SerializedName("shared_key_fingerprint") val sharedKeyFingerprint: String? = null,
        @SerializedName("error") val error: String? = null,
    )

    private data class Responder(
        val dispatcher: Dispatcher,
        val subscribed: Boolean,
    )

    private data class ShareablePrivateKey(
        val privateKeyPem: String,
        val fingerprint: String,
    )
}
