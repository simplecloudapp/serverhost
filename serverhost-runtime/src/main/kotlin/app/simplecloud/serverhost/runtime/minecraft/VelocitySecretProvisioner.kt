package app.simplecloud.serverhost.runtime.minecraft

import app.simplecloud.serverhost.runtime.secrets.controller.ControllerSecretsGateway
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptedSecrets
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyCrypto
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyManager
import kotlinx.coroutines.CancellationException
import org.apache.logging.log4j.LogManager
import java.security.SecureRandom
import java.util.*

internal const val VELOCITY_SECRET_KEY = "VELOCITY_SECRET"

internal class VelocitySecretProvisioner(
    private val secretsGateway: ControllerSecretsGateway,
    private val sharedKeyManager: SharedKeyManager,
    private val networkId: String,
    private val secretFactory: () -> String = ::generateSecret,
) {

    private val logger = LogManager.getLogger(VelocitySecretProvisioner::class.java)

    /**
     * Creates the network's Velocity forwarding secret if it has none. Returns whether the network has the secret now;
     * false if this serverhost doesn't hold the shared key yet or the controller failed, which is logged.
     */
    @Suppress("TooGenericExceptionCaught") // whatever fails is logged; the next shared key sync or start tries again
    suspend fun createIfMissing(): Boolean {
        if (sharedKeyManager.status != SharedKeyManager.Status.READY) {
            return false
        }
        return try {
            val fingerprint = requireNotNull(sharedKeyManager.canonicalFingerprint)
            val secrets = secretsGateway.listEncryptedSecrets()
            if (!containsVelocitySecret(secrets, fingerprint)) {
                create(fingerprint)
            }
            true
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            logger.error("Failed to ensure the Velocity network secret exists", error)
            false
        }
    }

    // A failed create is fine if the secret exists afterwards: another serverhost created it at the same time, or our
    // own create succeeded and only its answer was lost.
    @Suppress("TooGenericExceptionCaught") // whatever the create failed with, the list of secrets decides
    private suspend fun create(fingerprint: String) {
        try {
            secretsGateway.createEncryptedSecret(
                key = VELOCITY_SECRET_KEY,
                encryptedValue = encrypt(secretFactory()),
                fingerprint = fingerprint,
            )
            logger.info("Created missing {} network secret", VELOCITY_SECRET_KEY)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (createError: Exception) {
            val existsNow = velocitySecretExistsAfterFailedCreate(fingerprint, createError)
            when {
                existsNow -> logger.info(
                    "{} network secret exists after a failed create; using the stored secret",
                    VELOCITY_SECRET_KEY,
                )

                else -> throw createError
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // a failed check counts as missing; the create's failure is reported
    private suspend fun velocitySecretExistsAfterFailedCreate(fingerprint: String, createError: Exception): Boolean {
        return try {
            containsVelocitySecret(secretsGateway.listEncryptedSecrets(), fingerprint)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (revalidationError: Exception) {
            createError.addSuppressed(revalidationError)
            false
        }
    }

    private fun containsVelocitySecret(secrets: EncryptedSecrets, fingerprint: String): Boolean {
        require(secrets.fingerprint == fingerprint) {
            "Encrypted-secret list does not use the canonical shared key"
        }
        return secrets.secrets.any { it.key == VELOCITY_SECRET_KEY }
    }

    private fun encrypt(secret: String): String =
        sharedKeyManager.encrypt(
            secret.toByteArray(Charsets.UTF_8),
            SharedKeyCrypto.secretAad(networkId, VELOCITY_SECRET_KEY),
        )

    private companion object {
        fun generateSecret(): String {
            val bytes = ByteArray(64)
            SecureRandom().nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
