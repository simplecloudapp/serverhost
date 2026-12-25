package app.simplecloud.serverhost.runtime.secrets

import app.simplecloud.serverhost.runtime.secrets.controller.EncryptedSecret
import app.simplecloud.serverhost.runtime.secrets.controller.EncryptedSecrets
import app.simplecloud.serverhost.runtime.secrets.controller.FakeControllerSecretsGateway
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyCrypto
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyManager
import app.simplecloud.serverhost.runtime.secrets.sharedkey.controllerWithKey
import app.simplecloud.serverhost.runtime.secrets.sharedkey.readySharedKeyManager
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.KeyPair
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class NetworkSecretsProviderTest {

    @TempDir
    lateinit var tempDir: Path

    private val keyPath: Path
        get() = tempDir.resolve("shared-private.key")

    @Test
    fun `failed refresh serves stale secrets and backs off before retrying`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        val time = TestTimeSource()
        var currentValue = "first"
        var failRefresh = false
        gateway.listEncryptedSecretsHandler = {
            if (failRefresh) {
                error("controller unavailable")
            }
            encryptedSecretsResponse(testKeyPair, currentValue)
        }
        val provider = NetworkSecretsProvider(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
            cacheTtl = 100.milliseconds,
            failureRetryDelay = 50.milliseconds,
            timeSource = time,
        )

        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)

        time += 100.milliseconds
        failRefresh = true
        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(2, gateway.listEncryptedSecretsCalls)

        time += 25.milliseconds
        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(2, gateway.listEncryptedSecretsCalls)

        time += 25.milliseconds
        failRefresh = false
        currentValue = "second"
        assertEquals("second", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(3, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `missing peer key uses short retry delay instead of success ttl`() = runTest {
        val gateway = FakeControllerSecretsGateway().apply {
            listEncryptedSecretsHandler = { encryptedSecretsResponse(testKeyPair, "available") }
        }
        val manager = SharedKeyManager.load(controllerWithKey(testKeyPair), keyPath)
        assertEquals(
            SharedKeyManager.Status.AWAITING_PEER,
            manager.synchronizeWithController("serverhost-1"),
        )
        val time = TestTimeSource()
        val provider = NetworkSecretsProvider(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
            cacheTtl = 1_000.milliseconds,
            failureRetryDelay = 50.milliseconds,
            timeSource = time,
        )

        assertNull(provider.contextNode().node(SECRET_KEY).string)
        assertEquals(1, gateway.listEncryptedSecretsCalls)

        assertTrue(manager.adoptPrivateKeyPem(SharedKeyCrypto.encodePrivateKeyPem(testKeyPair.private)))
        time += 49.milliseconds
        assertNull(provider.contextNode().node(SECRET_KEY).string)
        assertEquals(1, gateway.listEncryptedSecretsCalls)

        time += 1.milliseconds
        assertEquals("available", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(2, gateway.listEncryptedSecretsCalls)
    }

    // The list says which key its envelopes are for. One for another key than the verified one counts as a failed
    // refresh, even if its envelopes happen to decrypt.
    @Test
    fun `a secret list for another key than the verified one keeps the previous secrets`() = runTest {
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        val time = TestTimeSource()
        val matchingList = encryptedSecretsResponse(testKeyPair, "first")
        val listForOtherKey = encryptedSecretsResponse(testKeyPair, "second").copy(
            fingerprint = SharedKeyCrypto.fingerprint(otherKeyPair.public),
        )
        val gateway = FakeControllerSecretsGateway().apply {
            listEncryptedSecretsHandler = { matchingList }
        }
        val provider = NetworkSecretsProvider(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
            cacheTtl = 100.milliseconds,
            timeSource = time,
        )
        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)

        gateway.listEncryptedSecretsHandler = { listForOtherKey }
        time += 100.milliseconds

        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(2, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `a secret that fails to decrypt is left out and the others are served`() = runTest {
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        val readableSecret = encryptedSecret(testKeyPair, SECRET_KEY, "readable")
        val brokenSecret = EncryptedSecret(key = "BROKEN", encryptedValue = "not an envelope")
        val gateway = FakeControllerSecretsGateway().apply {
            listEncryptedSecretsHandler = {
                EncryptedSecrets(listOf(brokenSecret, readableSecret), SharedKeyCrypto.fingerprint(testKeyPair.public))
            }
        }
        val provider = NetworkSecretsProvider(gateway, manager, NETWORK_ID)

        val secrets = provider.contextNode()

        assertEquals("readable", secrets.node(SECRET_KEY).string)
        assertTrue(secrets.node("BROKEN").virtual())
    }

    // The AAD binds an envelope to its network and key, so an envelope copied to another key doesn't decrypt.
    @Test
    fun `an envelope moved to another key is left out`() = runTest {
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        val envelope = encryptedSecret(testKeyPair, SECRET_KEY, "value").encryptedValue
        val movedSecret = EncryptedSecret(key = "OTHER_KEY", encryptedValue = envelope)
        val gateway = FakeControllerSecretsGateway().apply {
            listEncryptedSecretsHandler = {
                EncryptedSecrets(listOf(movedSecret), SharedKeyCrypto.fingerprint(testKeyPair.public))
            }
        }
        val provider = NetworkSecretsProvider(gateway, manager, NETWORK_ID)

        val secrets = provider.contextNode()

        assertTrue(secrets.node("OTHER_KEY").virtual())
    }

    @Test
    fun `concurrent workflow waits for in-flight refresh`() = runTest {
        val refreshStarted = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        val concurrentCallStarted = CountDownLatch(1)
        var blockRefresh = false
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        gateway.listEncryptedSecretsHandler = {
            if (blockRefresh) {
                refreshStarted.countDown()
                check(releaseRefresh.await(5, TimeUnit.SECONDS)) { "timed out waiting to release refresh" }
            }
            encryptedSecretsResponse(testKeyPair, if (blockRefresh) "second" else "first")
        }
        val time = TestTimeSource()
        val provider = NetworkSecretsProvider(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
            cacheTtl = 100.milliseconds,
            timeSource = time,
        )
        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)

        time += 100.milliseconds
        blockRefresh = true
        val refresh = CompletableFuture.supplyAsync { provider.contextNode() }
        check(refreshStarted.await(5, TimeUnit.SECONDS)) { "refresh did not start" }

        val concurrentResult = CompletableFuture.supplyAsync {
            concurrentCallStarted.countDown()
            provider.contextNode().node(SECRET_KEY).string
        }
        check(concurrentCallStarted.await(5, TimeUnit.SECONDS)) { "concurrent call did not start" }

        try {
            assertFalse(concurrentResult.isDone)
        } finally {
            releaseRefresh.countDown()
        }
        assertEquals("second", refresh.get(5, TimeUnit.SECONDS).node(SECRET_KEY).string)
        assertEquals("second", concurrentResult.get(5, TimeUnit.SECONDS))
        assertEquals(2, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `invalidation refreshes secrets before the cache ttl expires`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        var currentValue = "first"
        gateway.listEncryptedSecretsHandler = {
            encryptedSecretsResponse(testKeyPair, currentValue)
        }
        val provider = NetworkSecretsProvider(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )

        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)
        currentValue = "second"
        provider.invalidate()

        assertEquals("second", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(2, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `invalidation keeps the last secrets when the reload fails`() = runTest {
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        val firstList = encryptedSecretsResponse(testKeyPair, "first")
        gateway.listEncryptedSecretsHandler = { firstList }
        val provider = NetworkSecretsProvider(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
        )
        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)

        gateway.listEncryptedSecretsHandler = { error("controller unavailable") }
        provider.invalidate()

        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(2, gateway.listEncryptedSecretsCalls)
    }

    @Test
    fun `invalidation during a refresh waits for it and makes the next read refresh again`() = runTest {
        val refreshStarted = CountDownLatch(1)
        val releaseRefresh = CountDownLatch(1)
        var blockRefresh = false
        var currentValue = "first"
        val gateway = FakeControllerSecretsGateway()
        val manager = readySharedKeyManager(keyPath, testKeyPair)
        gateway.listEncryptedSecretsHandler = {
            if (blockRefresh) {
                refreshStarted.countDown()
                check(releaseRefresh.await(5, TimeUnit.SECONDS)) { "timed out waiting to release refresh" }
            }
            encryptedSecretsResponse(testKeyPair, currentValue)
        }
        val time = TestTimeSource()
        val provider = NetworkSecretsProvider(
            secretsGateway = gateway,
            sharedKeyManager = manager,
            networkId = NETWORK_ID,
            cacheTtl = 100.milliseconds,
            timeSource = time,
        )
        assertEquals("first", provider.contextNode().node(SECRET_KEY).string)

        time += 100.milliseconds
        currentValue = "second"
        blockRefresh = true
        val refresh = CompletableFuture.supplyAsync { provider.contextNode() }
        check(refreshStarted.await(5, TimeUnit.SECONDS)) { "refresh did not start" }

        val invalidation = CompletableFuture.runAsync { provider.invalidate() }
        try {
            assertFalse(invalidation.isDone)
        } finally {
            releaseRefresh.countDown()
        }
        assertEquals("second", refresh.get(5, TimeUnit.SECONDS).node(SECRET_KEY).string)
        invalidation.get(5, TimeUnit.SECONDS)

        blockRefresh = false
        currentValue = "third"
        assertEquals("third", provider.contextNode().node(SECRET_KEY).string)
        assertEquals(3, gateway.listEncryptedSecretsCalls)
    }

    private fun encryptedSecretsResponse(keyPair: KeyPair, value: String): EncryptedSecrets =
        EncryptedSecrets(
            secrets = listOf(encryptedSecret(keyPair, SECRET_KEY, value)),
            fingerprint = SharedKeyCrypto.fingerprint(keyPair.public),
        )

    private fun encryptedSecret(keyPair: KeyPair, key: String, value: String): EncryptedSecret =
        EncryptedSecret(
            key = key,
            encryptedValue = SharedKeyCrypto.encrypt(
                keyPair.public,
                value.toByteArray(),
                SharedKeyCrypto.secretAad(NETWORK_ID, key),
            ),
        )

    companion object {
        private const val NETWORK_ID = "network-1"
        private const val SECRET_KEY = "DATABASE_PASSWORD"
        private val testKeyPair: KeyPair by lazy(SharedKeyCrypto::generateKeyPair)
        private val otherKeyPair: KeyPair by lazy(SharedKeyCrypto::generateKeyPair)
    }
}
