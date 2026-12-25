package app.simplecloud.serverhost.runtime.minecraft

import app.simplecloud.serverhost.runtime.secrets.controller.EncryptedSecret
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptedSecrets
import app.simplecloud.serverhost.runtime.secrets.controller.FakeControllerSecretsGateway
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyCrypto
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyManager
import app.simplecloud.serverhost.runtime.secrets.sharedkey.controllerWithKey
import app.simplecloud.serverhost.runtime.secrets.sharedkey.readySharedKeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.KeyPair
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VelocitySecretProvisionerTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `creates a missing encrypted Velocity secret`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(tempDir.resolve("shared-private.key"), testKeyPair)
        val fingerprint = requireNotNull(manager.canonicalFingerprint)
        var createdValue: String? = null
        gateway.listEncryptedSecretsHandler = { EncryptedSecrets(emptyList(), fingerprint) }
        gateway.createEncryptedSecretHandler = { key, encryptedValue, submittedFingerprint ->
            assertEquals(VELOCITY_SECRET_KEY, key)
            assertEquals(fingerprint, submittedFingerprint)
            createdValue = encryptedValue
        }
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
            secretFactory = { "generated-velocity-secret" },
        )

        val available = provisioner.createIfMissing()

        val decrypted = manager.decrypt(
            requireNotNull(createdValue),
            SharedKeyCrypto.secretAad(NETWORK_ID, VELOCITY_SECRET_KEY),
        )
        assertEquals("generated-velocity-secret", String(decrypted))
        assertTrue(available)
        assertEquals(1, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `keeps an existing Velocity secret unchanged`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(tempDir.resolve("shared-private.key"), testKeyPair)
        gateway.listEncryptedSecretsHandler = {
            EncryptedSecrets(
                listOf(EncryptedSecret(VELOCITY_SECRET_KEY, "existing-envelope")),
                requireNotNull(manager.canonicalFingerprint),
            )
        }
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )

        val available = provisioner.createIfMissing()

        assertTrue(available)
        assertEquals(0, gateway.createEncryptedSecretCalls)
    }

    @Test
    fun `revalidates the Velocity secret when a concurrent create wins`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(tempDir.resolve("shared-private.key"), testKeyPair)
        val fingerprint = requireNotNull(manager.canonicalFingerprint)
        gateway.listEncryptedSecretsHandler = {
            if (gateway.listEncryptedSecretsCalls == 1) {
                EncryptedSecrets(emptyList(), fingerprint)
            } else {
                EncryptedSecrets(
                    listOf(EncryptedSecret(VELOCITY_SECRET_KEY, "concurrently-created-envelope")),
                    fingerprint,
                )
            }
        }
        gateway.createEncryptedSecretHandler = { _, _, _ ->
            error("secret already exists")
        }
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
            secretFactory = { "losing-velocity-secret" },
        )

        val available = provisioner.createIfMissing()

        assertTrue(available)
        assertEquals(1, gateway.createEncryptedSecretCalls)
        assertEquals(2, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `does not hide a failed create when the Velocity secret is still missing`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(tempDir.resolve("shared-private.key"), testKeyPair)
        val fingerprint = requireNotNull(manager.canonicalFingerprint)
        gateway.listEncryptedSecretsHandler = { EncryptedSecrets(emptyList(), fingerprint) }
        gateway.createEncryptedSecretHandler = { _, _, _ ->
            error("controller unavailable")
        }
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )

        val available = provisioner.createIfMissing()

        assertFalse(available)
        assertEquals(1, gateway.createEncryptedSecretCalls)
        assertEquals(2, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `does nothing while the shared key is not ready`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val keyPath = tempDir.resolve("shared-private.key")
        keyPath.writeText(SharedKeyCrypto.encodePrivateKeyPem(testKeyPair.private))
        val manager = SharedKeyManager.load(controllerWithKey(testKeyPair), keyPath)
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )

        val available = provisioner.createIfMissing()

        assertEquals(SharedKeyManager.Status.CONTROLLER_SYNC_PENDING, manager.status)
        assertFalse(available)
        assertEquals(0, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `creates nothing when the secrets list uses another shared key`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(tempDir.resolve("shared-private.key"), testKeyPair)
        gateway.listEncryptedSecretsHandler = { EncryptedSecrets(emptyList(), "other-fingerprint") }
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )

        val available = provisioner.createIfMissing()

        assertFalse(available)
        assertEquals(0, gateway.createEncryptedSecretCalls)
    }

    // A cancelled coroutine must end, not be reported as a failed provisioning.
    @Test
    fun `rethrows a cancellation while the secrets are listed`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(tempDir.resolve("shared-private.key"), testKeyPair)
        gateway.listEncryptedSecretsHandler = { throw CancellationException("cancelled while listing") }
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )

        assertFailsWith<CancellationException> { provisioner.createIfMissing() }
    }

    // A cancelled create is no failed create, so the list isn't asked whether the secret exists after all.
    @Test
    fun `rethrows a cancellation while the secret is created`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(tempDir.resolve("shared-private.key"), testKeyPair)
        val fingerprint = requireNotNull(manager.canonicalFingerprint)
        gateway.listEncryptedSecretsHandler = { EncryptedSecrets(emptyList(), fingerprint) }
        gateway.createEncryptedSecretHandler = { _, _, _ -> throw CancellationException("cancelled while creating") }
        val provisioner = VelocitySecretProvisioner(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )

        assertFailsWith<CancellationException> { provisioner.createIfMissing() }

        assertEquals(1, gateway.listEncryptedSecretsCalls)
    }

    private companion object {
        const val NETWORK_ID = "network-1"
        val testKeyPair: KeyPair by lazy(SharedKeyCrypto::generateKeyPair)
    }
}
