package app.simplecloud.serverhost.runtime.secrets.sharedkey

import app.simplecloud.serverhost.runtime.secrets.controller.ControllerSharedKeyGateway
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptionKey
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptionKeyRegistration
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.nio.file.Path
import java.security.PrivateKey
import java.util.concurrent.atomic.AtomicReference

/**
 * Owns the shared private key of this serverhost.
 *
 * Every serverhost of a network shares one keypair. The controller stores only the public half, with which the
 * dashboard and the serverhosts encrypt network secrets. The private half lives in [privateKeyPath] on the
 * serverhosts and is passed between them by [SharedKeyPeerSync], never through the controller.
 *
 * Which key is canonical is settled in three steps:
 *  1. [load] reads the key saved in [privateKeyPath], if there is one, as this serverhost's candidate.
 *  2. [synchronizeWithController] can be retried. If the controller has no key yet, this serverhost registers its
 *     candidate, or a new key once that is saved. Otherwise it keeps its candidate only if it is the controller's key.
 *  3. If another serverhost holds the canonical key, [SharedKeyPeerSync] fetches it from a peer and passes it to
 *     [adoptPrivateKeyPem].
 */
class SharedKeyManager private constructor(
    private val sharedKeyGateway: ControllerSharedKeyGateway,
    private val privateKeyPath: Path,
    savedKey: PrivateKey?,
) {

    enum class Status {
        /** This serverhost holds the shared private key. */
        READY,

        /** Local state is loaded, but controller reconciliation still needs to complete. */
        CONTROLLER_SYNC_PENDING,

        /** The controller key is known, but its private half must be fetched from a peer. */
        AWAITING_PEER,
    }

    private val logger = LogManager.getLogger(SharedKeyManager::class.java)

    private val privateKey = AtomicReference<PrivateKey?>(null)

    // The key saved in privateKeyPath that the controller hasn't confirmed yet: the one loaded at the start, or a new
    // one once it is saved. Only a saved key is registered, so the canonical key always survives a restart.
    private val candidateKey = AtomicReference(savedKey)

    // A generated key that couldn't be saved yet. A retry saves it again instead of generating another one, which
    // takes seconds of CPU.
    private val unsavedKey = AtomicReference<PrivateKey?>(null)

    private val currentStatus = AtomicReference(Status.CONTROLLER_SYNC_PENDING)

    private val currentCanonicalFingerprint = AtomicReference<String?>(null)

    val status: Status
        get() = currentStatus.get()

    /** Fingerprint of the network's canonical shared public key, as registered with the controller. */
    val canonicalFingerprint: String?
        get() = currentCanonicalFingerprint.get()

    fun hasPrivateKey(): Boolean = privateKey.get() != null

    fun decrypt(envelopeBase64: String, aad: ByteArray): ByteArray {
        val key = checkNotNull(privateKey.get()) { "The shared private key is not available on this serverhost yet" }
        return SharedKeyCrypto.decrypt(key, envelopeBase64, aad)
    }

    fun encrypt(plaintext: ByteArray, aad: ByteArray): String {
        val key = checkNotNull(privateKey.get()) { "The shared private key is not available on this serverhost yet" }
        return SharedKeyCrypto.encrypt(SharedKeyCrypto.publicKeyOf(key), plaintext, aad)
    }

    fun privateKeyPem(): String? {
        val key = privateKey.get() ?: return null
        return SharedKeyCrypto.encodePrivateKeyPem(key)
    }

    suspend fun synchronizeWithController(serverhostId: String): Status {
        if (status != Status.CONTROLLER_SYNC_PENDING) {
            return status
        }

        val localKey = candidateKey.get()
        val controllerKey = try {
            sharedKeyGateway.getEncryptionKey()
        } catch (e: Exception) {
            logger.error("Failed to fetch the network encryption key from the controller: {}", e.message)
            return markControllerSyncPending()
        }

        if (controllerKey == null) {
            return registerSharedKey(localKey, serverhostId)
        }

        val controllerFingerprint = validateControllerKey(controllerKey) ?: return markControllerSyncPending()
        return reconcileLocalKey(localKey, controllerFingerprint)
    }

    private suspend fun registerSharedKey(localKey: PrivateKey?, serverhostId: String): Status =
        when (localKey) {
            null -> registerNewKey(serverhostId)
            else -> registerCandidate(localKey, serverhostId)
        }

    private suspend fun registerNewKey(serverhostId: String): Status {
        val newKey = unsavedKey.get() ?: generateKey()
        val saved = savePrivateKey(newKey)
        if (!saved) {
            unsavedKey.set(newKey)
            logger.error("Shared public key will not be registered until its private key can be saved")
            return markControllerSyncPending()
        }

        unsavedKey.set(null)
        candidateKey.set(newKey)
        return registerCandidate(newKey, serverhostId)
    }

    private fun generateKey(): PrivateKey {
        logger.info(
            "No shared key registered for this network yet, generating a new RSA-{} keypair...",
            SharedKeyCrypto.RSA_KEY_BITS,
        )
        return SharedKeyCrypto.generateKeyPair().private
    }

    private suspend fun registerCandidate(candidate: PrivateKey, serverhostId: String): Status {
        val publicKeyPem = SharedKeyCrypto.encodePublicKeyPem(SharedKeyCrypto.publicKeyOf(candidate))
        val response = sendRegistration(publicKeyPem, serverhostId)
            ?: return markControllerSyncPending()
        val responseFingerprint = validateRegistrationResponse(response)
            ?: return markControllerSyncPending()

        return handleRegistrationResponse(
            response = response,
            responseFingerprint = responseFingerprint,
            candidate = candidate,
        )
    }

    private fun validateControllerKey(response: EncryptionKey): String? {
        return try {
            validatedFingerprint(response.publicKeyPem, response.fingerprint)
        } catch (e: Exception) {
            logger.error("Controller returned an invalid network encryption key: {}", e.message)
            null
        }
    }

    private fun reconcileLocalKey(localKey: PrivateKey?, controllerFingerprint: String): Status {
        currentCanonicalFingerprint.set(controllerFingerprint)
        if (localKey == null) {
            return waitForPeer(controllerFingerprint)
        }

        val localFingerprint = SharedKeyCrypto.fingerprint(SharedKeyCrypto.publicKeyOf(localKey))
        if (localFingerprint == controllerFingerprint) {
            return useVerifiedLocalKey(localKey)
        }

        discardMismatchedLocalKey(localFingerprint, controllerFingerprint)
        return waitForPeer(controllerFingerprint)
    }

    private fun useVerifiedLocalKey(localKey: PrivateKey): Status {
        adoptVerified(localKey)
        logger.info("Shared private key loaded from {} (fingerprint {})", privateKeyPath, shortFingerprint())
        return Status.READY
    }

    private fun discardMismatchedLocalKey(localFingerprint: String, controllerFingerprint: String) {
        logger.warn(
            "Local shared key does not match the network's registered key ({} != {}); it will be replaced via peer sync",
            localFingerprint.take(12),
            controllerFingerprint.take(12),
        )
        archiveStaleSharedPrivateKey(privateKeyPath)
        candidateKey.set(null)
    }

    private fun waitForPeer(fingerprint: String): Status {
        logger.info(
            "This serverhost does not hold the shared private key yet; it will be requested from peer serverhosts (fingerprint {})",
            fingerprint.take(12),
        )
        return setStatus(Status.AWAITING_PEER)
    }

    private suspend fun sendRegistration(
        publicKeyPem: String,
        serverhostId: String,
    ): EncryptionKeyRegistration? {
        return try {
            sharedKeyGateway.registerEncryptionKey(publicKeyPem, serverhostId)
        } catch (e: Exception) {
            logger.error("Failed to register the shared public key with the controller: {}", e.message)
            null
        }
    }

    private fun validateRegistrationResponse(response: EncryptionKeyRegistration): String? {
        return try {
            validatedFingerprint(response.publicKeyPem, response.fingerprint)
        } catch (e: Exception) {
            logger.error("Controller returned an invalid key-registration response: {}", e.message)
            null
        }
    }

    private fun handleRegistrationResponse(
        response: EncryptionKeyRegistration,
        responseFingerprint: String,
        candidate: PrivateKey,
    ): Status {
        if (response.submittedKeyIsCanonical) {
            return finishRegistration(candidate, responseFingerprint)
        }
        return usePeerRegistration(responseFingerprint)
    }

    private fun finishRegistration(candidate: PrivateKey, responseFingerprint: String): Status {
        currentCanonicalFingerprint.set(responseFingerprint)
        adoptVerified(candidate)
        logger.info("Shared keypair registered with the controller (fingerprint {})", shortFingerprint())
        return Status.READY
    }

    private fun usePeerRegistration(responseFingerprint: String): Status {
        currentCanonicalFingerprint.set(responseFingerprint)
        logger.info(
            "Another serverhost registered the shared key first (fingerprint {}); requesting the private key from peers",
            responseFingerprint.take(12),
        )
        archiveStaleSharedPrivateKey(privateKeyPath)
        candidateKey.set(null)
        return waitForPeer(responseFingerprint)
    }

    /**
     * Adopts a private key received from a peer serverhost if it matches the canonical key, and saves it. A key that
     * can't be saved is still used; after a restart, it is requested from a peer again.
     */
    fun adoptPrivateKeyPem(pem: String): Boolean {
        val key = try {
            SharedKeyCrypto.parsePrivateKeyPem(pem)
        } catch (e: Exception) {
            logger.error("Received an unparsable shared private key from a peer: {}", e.message)
            return false
        }

        val fingerprint = SharedKeyCrypto.fingerprint(SharedKeyCrypto.publicKeyOf(key))
        if (fingerprint != canonicalFingerprint) {
            logger.error(
                "Received a shared private key that does not match the canonical public key ({} != {})",
                fingerprint.take(12),
                canonicalFingerprint?.take(12),
            )
            return false
        }

        val saved = savePrivateKey(key)
        adoptVerified(key)
        logAdoptedPeerKey(saved)
        return true
    }

    private fun logAdoptedPeerKey(saved: Boolean) {
        when {
            saved -> logger.info(
                "Shared private key synchronized from a peer serverhost (fingerprint {})",
                shortFingerprint(),
            )

            else -> logger.warn(
                "Shared private key synchronized from a peer serverhost (fingerprint {}), but not saved; " +
                    "it will be requested from a peer again after a restart",
                shortFingerprint(),
            )
        }
    }

    private fun adoptVerified(key: PrivateKey) {
        privateKey.set(key)
        candidateKey.set(null)
        unsavedKey.set(null)
        currentStatus.set(Status.READY)
    }

    private fun savePrivateKey(key: PrivateKey): Boolean =
        try {
            writeSharedPrivateKey(privateKeyPath, key)
            true
        } catch (e: IOException) {
            logger.error("Failed to save the shared private key to {}: {}", privateKeyPath, e.message)
            false
        }

    private fun shortFingerprint(): String = canonicalFingerprint?.take(12) ?: "unknown"

    private fun markControllerSyncPending(): Status {
        currentCanonicalFingerprint.set(null)
        return setStatus(Status.CONTROLLER_SYNC_PENDING)
    }

    private fun validatedFingerprint(publicKeyPem: String, expectedFingerprint: String): String {
        val actualFingerprint = SharedKeyCrypto.fingerprint(SharedKeyCrypto.parsePublicKeyPem(publicKeyPem))
        require(actualFingerprint == expectedFingerprint) {
            "public key fingerprint does not match the declared fingerprint"
        }
        return actualFingerprint
    }

    private fun setStatus(newStatus: Status): Status {
        currentStatus.set(newStatus)
        return newStatus
    }

    companion object {
        /**
         * A manager for the key in [privateKeyPath]. Loading the key makes the key files readable only by their owner
         * and archives an unreadable key file (see [restrictAndLoadSharedPrivateKey]); the controller is first
         * contacted by [synchronizeWithController].
         */
        internal fun load(sharedKeyGateway: ControllerSharedKeyGateway, privateKeyPath: Path): SharedKeyManager =
            SharedKeyManager(sharedKeyGateway, privateKeyPath, restrictAndLoadSharedPrivateKey(privateKeyPath))
    }
}
