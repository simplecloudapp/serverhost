package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.runtime.secrets.controller.ControllerSharedKeyGateway
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptionKey
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptionKeyRegistration
import app.simplecloud.serverhost.runtime.secrets.controller.FakeControllerSharedKeyGateway
import app.simplecloud.serverhost.runtime.test.startRecordingInfo
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPair
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectory
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SharedKeyManagerTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `controller synchronization can be retried after the controller recovers`() = runTest {
        val controllerKey = testKeyPair
        val gateway = FakeControllerSharedKeyGateway().apply {
            getEncryptionKeyHandler = { error("controller unavailable") }
        }
        val keyPath = tempDir.resolve("shared-private.key")
        val manager = SharedKeyManager.load(gateway, keyPath)

        assertEquals(
            SharedKeyManager.Status.CONTROLLER_SYNC_PENDING,
            manager.synchronizeWithController("serverhost-1"),
        )

        gateway.getEncryptionKeyHandler = { encryptionKeyResponse(controllerKey) }

        assertEquals(SharedKeyManager.Status.AWAITING_PEER, manager.synchronizeWithController("serverhost-1"))
        assertEquals(2, gateway.getEncryptionKeyCalls)
        assertFalse(manager.hasPrivateKey())
    }

    @Test
    fun `construction loads local state without contacting the controller`() = runTest {
        val keyPath = tempDir.resolve("shared-private.key")
        val diskKeyPem = SharedKeyCrypto.encodePrivateKeyPem(testKeyPair.private)
        keyPath.writeText(diskKeyPem)
        val gateway = FakeControllerSharedKeyGateway().apply {
            getEncryptionKeyHandler = { encryptionKeyResponse(testKeyPair) }
        }
        val manager = SharedKeyManager.load(gateway, keyPath)

        assertEquals(SharedKeyManager.Status.CONTROLLER_SYNC_PENDING, manager.status)
        assertEquals(0, gateway.getEncryptionKeyCalls)
        assertEquals(SharedKeyManager.Status.READY, manager.synchronizeWithController("serverhost-1"))
    }

    @Test
    fun `registration candidate survives a lost registration response`() = runTest {
        var registeredPublicKeyPem: String? = null
        val gateway = FakeControllerSharedKeyGateway().apply {
            getEncryptionKeyHandler = { null }
            registerEncryptionKeyHandler = { publicKeyPem, _ ->
                registeredPublicKeyPem = publicKeyPem
                error("response lost")
            }
        }
        val keyPath = tempDir.resolve("shared-private.key")
        val manager = SharedKeyManager.load(gateway, keyPath)

        assertEquals(
            SharedKeyManager.Status.CONTROLLER_SYNC_PENDING,
            manager.synchronizeWithController("serverhost-1"),
        )
        assertTrue(keyPath.exists())

        gateway.getEncryptionKeyHandler = { error("controller still unavailable") }
        assertEquals(
            SharedKeyManager.Status.CONTROLLER_SYNC_PENDING,
            manager.synchronizeWithController("serverhost-1"),
        )
        assertFalse(manager.hasPrivateKey())

        val registeredPublicKey = SharedKeyCrypto.parsePublicKeyPem(checkNotNull(registeredPublicKeyPem))
        gateway.getEncryptionKeyHandler = {
            EncryptionKey(
                publicKeyPem = checkNotNull(registeredPublicKeyPem),
                fingerprint = SharedKeyCrypto.fingerprint(registeredPublicKey),
            )
        }

        assertEquals(SharedKeyManager.Status.READY, manager.synchronizeWithController("serverhost-1"))
        assertTrue(manager.hasPrivateKey())
        assertEquals(
            SharedKeyCrypto.fingerprint(registeredPublicKey),
            SharedKeyCrypto.fingerprint(
                SharedKeyCrypto.publicKeyOf(SharedKeyCrypto.parsePrivateKeyPem(keyPath.readText())),
            ),
        )
    }

    @Test
    fun `unverified disk key is reconciled when the controller recovers`() = runTest {
        val keyPath = tempDir.resolve("shared-private.key")
        val diskKeyPem = SharedKeyCrypto.encodePrivateKeyPem(testKeyPair.private)
        keyPath.writeText(diskKeyPem)
        val gateway = FakeControllerSharedKeyGateway().apply {
            getEncryptionKeyHandler = { error("controller unavailable") }
        }
        val manager = SharedKeyManager.load(gateway, keyPath)

        assertEquals(
            SharedKeyManager.Status.CONTROLLER_SYNC_PENDING,
            manager.synchronizeWithController("serverhost-1"),
        )
        assertFalse(manager.hasPrivateKey())

        gateway.getEncryptionKeyHandler = { encryptionKeyResponse(otherKeyPair) }
        assertEquals(SharedKeyManager.Status.AWAITING_PEER, manager.synchronizeWithController("serverhost-1"))
        assertFalse(manager.hasPrivateKey())
        assertFalse(keyPath.exists())
        assertEquals(diskKeyPem, readArchivedKeyFile(keyPath))
    }

    @Test
    fun `new public key is not registered when its private key cannot be saved`() = runTest {
        val nonDirectory = tempDir.resolve("not-a-directory")
        nonDirectory.writeText("blocking file")
        val gateway = FakeControllerSharedKeyGateway().apply {
            getEncryptionKeyHandler = { null }
        }
        val keyPath = nonDirectory.resolve("shared-private.key")
        val manager = SharedKeyManager.load(gateway, keyPath)

        assertEquals(
            SharedKeyManager.Status.CONTROLLER_SYNC_PENDING,
            manager.synchronizeWithController("serverhost-1"),
        )
        assertEquals(0, gateway.registerEncryptionKeyCalls)
        assertFalse(manager.hasPrivateKey())
    }

    @Test
    fun `a generated key that can't be saved is saved again on retry instead of generating another`() = runTest {
        val keyDirectory = tempDir.resolve("keys")
        keyDirectory.writeText("blocking file")
        val gateway = FakeControllerSharedKeyGateway().apply {
            getEncryptionKeyHandler = { null }
            registerEncryptionKeyHandler = { publicKeyPem, _ ->
                val fingerprint = SharedKeyCrypto.fingerprint(SharedKeyCrypto.parsePublicKeyPem(publicKeyPem))
                EncryptionKeyRegistration(submittedKeyIsCanonical = true, publicKeyPem, fingerprint)
            }
        }
        val manager = SharedKeyManager.load(gateway, keyDirectory.resolve("shared-private.key"))

        val generationLines = startRecordingInfo(SharedKeyManager::class.java).use { recorded ->
            manager.synchronizeWithController("serverhost-1")
            manager.synchronizeWithController("serverhost-1")
            Files.delete(keyDirectory)
            keyDirectory.createDirectory()
            manager.synchronizeWithController("serverhost-1")
            recorded.messages.filter { message -> message.contains("generating a new") }
        }

        assertEquals(1, generationLines.size, "Expected one generated key, but got: $generationLines")
        assertEquals(1, gateway.registerEncryptionKeyCalls)
    }

    // An unreadable key file that can't be archived stays in place. The generated key must still be saved before its
    // public half is registered, or the canonical key would exist only in memory.
    @Test
    fun `a generated key is not registered while an unarchivable unreadable key file is in its place`() = runTest {
        val keyDirectory = tempDir.resolve("keys").createDirectory()
        val keyPath = keyDirectory.resolve("shared-private.key")
        keyPath.writeText("not a key")
        val gateway = FakeControllerSharedKeyGateway()
        Files.setPosixFilePermissions(keyDirectory, PosixFilePermissions.fromString("r-x------"))
        try {
            assumeFalse(Files.isWritable(keyDirectory), "the user can write to read-only directories")
            val manager = SharedKeyManager.load(gateway, keyPath)

            val status = manager.synchronizeWithController("serverhost-1")

            assertEquals(SharedKeyManager.Status.CONTROLLER_SYNC_PENDING, status)
            assertEquals(0, gateway.registerEncryptionKeyCalls)
            assertFalse(manager.hasPrivateKey())
            assertEquals("not a key", keyPath.readText())
        } finally {
            Files.setPosixFilePermissions(keyDirectory, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun `a peer key that matches the canonical key is adopted and saved`() = runTest {
        val keyPath = tempDir.resolve("shared-private.key")
        val manager = SharedKeyManager.load(controllerWithKey(testKeyPair), keyPath)
        assertEquals(SharedKeyManager.Status.AWAITING_PEER, manager.synchronizeWithController("serverhost-1"))
        val peerKeyPem = SharedKeyCrypto.encodePrivateKeyPem(testKeyPair.private)

        val adopted = manager.adoptPrivateKeyPem(peerKeyPem)

        assertTrue(adopted)
        assertEquals(SharedKeyManager.Status.READY, manager.status)
        assertEquals(peerKeyPem, keyPath.readText())
    }

    // The key file's directory can't be created, because a file has its name.
    @Test
    fun `a peer key that can't be saved is still used, with a warning that it isn't saved`() = runTest {
        val blockingFile = tempDir.resolve("not-a-directory")
        blockingFile.writeText("blocking file")
        val keyPath = blockingFile.resolve("shared-private.key")
        val manager = SharedKeyManager.load(controllerWithKey(testKeyPair), keyPath)
        assertEquals(SharedKeyManager.Status.AWAITING_PEER, manager.synchronizeWithController("serverhost-1"))
        val peerKeyPem = SharedKeyCrypto.encodePrivateKeyPem(testKeyPair.private)

        val (adopted, warnings) = startRecordingWarnings(SharedKeyManager::class.java).use { recorded ->
            val adopted = manager.adoptPrivateKeyPem(peerKeyPem)
            adopted to recorded.messages.toList()
        }

        val fingerprint = SharedKeyCrypto.fingerprint(testKeyPair.public).take(12)
        val expectedWarning = "Shared private key synchronized from a peer serverhost (fingerprint $fingerprint), " +
            "but not saved; it will be requested from a peer again after a restart"
        assertTrue(adopted)
        assertEquals(SharedKeyManager.Status.READY, manager.status)
        assertEquals(listOf(expectedWarning), warnings)
        assertFalse(keyPath.exists())
    }

    @Test
    fun `a peer key that doesn't match the canonical key is rejected and not saved`() = runTest {
        val keyPath = tempDir.resolve("shared-private.key")
        val manager = SharedKeyManager.load(controllerWithKey(testKeyPair), keyPath)
        assertEquals(SharedKeyManager.Status.AWAITING_PEER, manager.synchronizeWithController("serverhost-1"))
        val otherKeyPem = SharedKeyCrypto.encodePrivateKeyPem(otherKeyPair.private)

        val adopted = manager.adoptPrivateKeyPem(otherKeyPem)

        assertFalse(adopted)
        assertFalse(manager.hasPrivateKey())
        assertEquals(SharedKeyManager.Status.AWAITING_PEER, manager.status)
        assertFalse(keyPath.exists())
    }

    @Test
    fun `competing first registrations converge on the winning key`() = runTest {
        val gateway = RacingControllerSharedKeyGateway()
        val firstKeyPath = tempDir.resolve("first.key")
        val first = SharedKeyManager.load(gateway, firstKeyPath)
        val secondKeyPath = tempDir.resolve("second.key")
        val second = SharedKeyManager.load(gateway, secondKeyPath)

        val statuses = awaitAll(
            async { first.synchronizeWithController("serverhost-1") },
            async { second.synchronizeWithController("serverhost-2") },
        )

        assertEquals(
            setOf(SharedKeyManager.Status.READY, SharedKeyManager.Status.AWAITING_PEER),
            statuses.toSet(),
        )

        val winner = if (first.status == SharedKeyManager.Status.READY) first else second
        val loser = if (winner === first) second else first
        assertTrue(loser.adoptPrivateKeyPem(assertNotNull(winner.privateKeyPem())))
        assertEquals(SharedKeyManager.Status.READY, first.status)
        assertEquals(SharedKeyManager.Status.READY, second.status)
        assertEquals(first.canonicalFingerprint, second.canonicalFingerprint)
        val loserKeyPath = if (loser === first) firstKeyPath else secondKeyPath
        val archivedLoserKey = SharedKeyCrypto.parsePrivateKeyPem(readArchivedKeyFile(loserKeyPath))
        val archivedLoserFingerprint = SharedKeyCrypto.fingerprint(SharedKeyCrypto.publicKeyOf(archivedLoserKey))
        val losingFingerprint = gateway.submittedFingerprints.single { fingerprint ->
            fingerprint != first.canonicalFingerprint
        }
        assertEquals(losingFingerprint, archivedLoserFingerprint)
    }

    // The text of the single `.stale-*` file the manager archived [keyPath] to.
    private fun readArchivedKeyFile(keyPath: Path): String {
        val archivedFiles = tempDir.listDirectoryEntries("${keyPath.name}.stale-*")
        return archivedFiles.single().readText()
    }

    private fun encryptionKeyResponse(keyPair: KeyPair): EncryptionKey =
        EncryptionKey(
            publicKeyPem = SharedKeyCrypto.encodePublicKeyPem(keyPair.public),
            fingerprint = SharedKeyCrypto.fingerprint(keyPair.public),
        )

    companion object {
        private val testKeyPair: KeyPair by lazy(SharedKeyCrypto::generateKeyPair)
        private val otherKeyPair: KeyPair by lazy(SharedKeyCrypto::generateKeyPair)
    }

    private class RacingControllerSharedKeyGateway : ControllerSharedKeyGateway {
        private val bothHostsReadEmptyState = CompletableDeferred<Unit>()
        private var reads = 0
        private var canonicalKey: EncryptionKey? = null
        val submittedFingerprints = CopyOnWriteArrayList<String>()

        override suspend fun getEncryptionKey(): EncryptionKey? {
            reads++
            if (reads == 2) {
                bothHostsReadEmptyState.complete(Unit)
            }
            bothHostsReadEmptyState.await()
            return null
        }

        override suspend fun registerEncryptionKey(
            publicKeyPem: String,
            serverhostId: String,
        ): EncryptionKeyRegistration = synchronized(this) {
            val submittedKey = EncryptionKey(
                publicKeyPem = publicKeyPem,
                fingerprint = SharedKeyCrypto.fingerprint(SharedKeyCrypto.parsePublicKeyPem(publicKeyPem)),
            )
            submittedFingerprints += submittedKey.fingerprint
            if (canonicalKey == null) {
                canonicalKey = submittedKey
            }
            val winner = checkNotNull(canonicalKey)
            val submittedKeyIsCanonical = winner.fingerprint == submittedKey.fingerprint
            EncryptionKeyRegistration(
                submittedKeyIsCanonical = submittedKeyIsCanonical,
                publicKeyPem = winner.publicKeyPem,
                fingerprint = winner.fingerprint,
            )
        }
    }
}
