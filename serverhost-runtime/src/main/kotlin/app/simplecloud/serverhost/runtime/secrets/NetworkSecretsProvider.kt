package app.simplecloud.serverhost.runtime.secrets

import app.simplecloud.serverhost.runtime.secrets.controller.ControllerSecretsGateway
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptedSecret
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptedSecrets
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyCrypto
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyManager
import kotlinx.coroutines.runBlocking
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.security.GeneralSecurityException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Provides the decrypted network secrets as a workflow context section, so
 * workflows and configurators can reference them via `{{ secrets.<KEY> }}`.
 *
 * The decrypted values live in this in-memory cache and in the context of running workflows. The
 * `simplecloud/apply-secrets` step writes them into the server files that reference them; the file browser shows such
 * a file with its placeholders and refuses to show one it can't turn back into placeholders. The serverhost doesn't
 * log them or send them over NATS by itself, but a workflow step passes on what its workflow references: an `upload`
 * step whose bearer token references a secret sends its value to the upload URL.
 */
class NetworkSecretsProvider internal constructor(
    private val secretsGateway: ControllerSecretsGateway,
    private val sharedKeyManager: SharedKeyManager,
    private val networkId: String,
    cacheTtl: Duration = 2.seconds,
    failureRetryDelay: Duration = 15.seconds,
    timeSource: TimeSource = TimeSource.Monotonic,
) {

    private val logger = LogManager.getLogger(NetworkSecretsProvider::class.java)

    private val cache = RefreshingCache(
        description = "network secrets",
        initialValue = emptyMap(),
        maxAge = cacheTtl,
        retryDelay = failureRetryDelay,
        timeSource = timeSource,
        load = { fetchAndDecryptSecrets() },
    )

    fun contextNode(): ConfigurationNode {
        val node = BasicConfigurationNode.root()
        for ((key, value) in cache.get()) {
            node.node(key).set(value)
        }
        return node
    }

    fun invalidate() = cache.invalidate()

    private fun fetchAndDecryptSecrets(): Map<String, String> {
        val response = runBlocking { secretsGateway.listEncryptedSecrets() }
        return decryptSecrets(response)
    }

    private fun decryptSecrets(response: EncryptedSecrets): Map<String, String> {
        if (response.secrets.isEmpty()) {
            return emptyMap()
        }

        requireMatchingSharedKey(response.fingerprint)
        val decryptedSecrets = response.secrets.mapNotNull { secret -> decryptOrLeaveOut(secret) }
        return decryptedSecrets.toMap()
    }

    private fun requireMatchingSharedKey(responseFingerprint: String) {
        check(sharedKeyManager.hasPrivateKey()) {
            "the shared private key is not available on this serverhost yet"
        }
        val canonicalFingerprint = checkNotNull(sharedKeyManager.canonicalFingerprint) {
            "the controller has not confirmed the shared key yet"
        }
        check(responseFingerprint == canonicalFingerprint) {
            "the secret list is encrypted for another shared key than the verified one"
        }
    }

    // A secret that can't be decrypted is left out, so that the others still reach workflows. A server that references
    // it then fails to start with "Missing secret". The log names the key, never a value.
    private fun decryptOrLeaveOut(secret: EncryptedSecret): Pair<String, String>? {
        return try {
            secret.key to decrypt(secret)
        } catch (error: GeneralSecurityException) {
            logDecryptionFailure(secret, error)
            null
        } catch (error: IllegalArgumentException) {
            logDecryptionFailure(secret, error)
            null
        }
    }

    private fun decrypt(secret: EncryptedSecret): String {
        val aad = SharedKeyCrypto.secretAad(networkId, secret.key)
        val plaintext = sharedKeyManager.decrypt(secret.encryptedValue, aad)
        return String(plaintext, Charsets.UTF_8)
    }

    private fun logDecryptionFailure(secret: EncryptedSecret, error: Exception) {
        logger.error(
            "Failed to decrypt network secret '{}'; workflows won't see it: {}",
            secret.key,
            error.javaClass.simpleName,
        )
    }
}
