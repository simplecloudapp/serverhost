package app.simplecloud.serverhost.runtime.keepalive

import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.NetworkCredentials
import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.process.java.JavaInstallation
import app.simplecloud.serverhost.runtime.process.java.JavaInstallationCache
import build.buf.gen.simplecloud.controller.v2.ServerhostKeepAliveRequest
import build.buf.gen.simplecloud.controller.v2.ServerhostKeepAliveResponse
import io.nats.client.Message
import io.nats.client.impl.NatsMessage
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ServerhostKeepAliveJavaCacheTest {

    @TempDir
    lateinit var temporaryDirectory: Path

    private val java21 by lazy { installation("21.0.8") }
    private val java25 by lazy { installation("25.0.1") }
    private val requests = LinkedBlockingQueue<ServerhostKeepAliveRequest>()

    @Test
    fun `keep alive refreshes the cache used by starts and reports its versions`() {
        val detected = AtomicReference(listOf(java21))
        val cache = JavaInstallationCache { detected.get() }
        cache.refresh()
        Files.delete(Path.of(java21.executablePath))
        detected.set(listOf(java25))

        val request = sendFirstKeepAlive(cache)

        assertEquals(listOf(25), request.installedJavaVersionsList)
        assertEquals(java25, cache.findFirstJavaOrRediscover("25"))
        assertNull(cache.findFirstJavaOrRediscover("21"))
    }

    @Test
    fun `keep alive reports the previous versions when discovery fails`() {
        val discoveryFails = AtomicReference(false)
        val cache = JavaInstallationCache {
            check(!discoveryFails.get()) { "Discovery failed" }
            listOf(java21)
        }
        cache.refresh()
        discoveryFails.set(true)

        val request = sendFirstKeepAlive(cache)

        assertEquals(listOf(21), request.installedJavaVersionsList)
        assertEquals(java21, cache.findFirstJavaOrRediscover("21"))
    }

    private fun sendFirstKeepAlive(cache: JavaInstallationCache): ServerhostKeepAliveRequest {
        val identity = ServerhostIdentity(NetworkCredentials("network", "secret"), "host")
        val coordinator = ServerhostKeepAliveCoordinator(recordingSender(), identity, 0, cache) {}
        try {
            coordinator.start()
            return assertNotNull(requests.poll(5, TimeUnit.SECONDS))
        } finally {
            coordinator.stop()
        }
    }

    // Lookups check that the cached `java` still exists, so each installation gets a file.
    private fun installation(version: String): JavaInstallation {
        val javaExecutable = temporaryDirectory.resolve("$version/bin/java")
        Files.createDirectories(javaExecutable.parent)
        Files.createFile(javaExecutable)
        return JavaInstallation(version, javaExecutable.toString())
    }

    private fun recordingSender(): NatsSender = object : NatsSender {
        override fun publish(subject: String, body: ByteArray) = error("Unexpected publish on '$subject'")

        override fun request(subject: String, body: ByteArray): CompletableFuture<Message> {
            requests.add(ServerhostKeepAliveRequest.parseFrom(body))
            val reply = NatsMessage("reply", null, ServerhostKeepAliveResponse.getDefaultInstance().toByteArray())
            return CompletableFuture.completedFuture(reply)
        }
    }
}
