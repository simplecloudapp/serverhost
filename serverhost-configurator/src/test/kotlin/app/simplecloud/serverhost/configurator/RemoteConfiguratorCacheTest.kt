package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.shared.http.HttpTransferException
import com.sun.net.httpserver.HttpServer
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RemoteConfiguratorCacheTest {

    @TempDir
    lateinit var directory: Path

    private lateinit var server: HttpServer
    private val requests = AtomicInteger()
    private val status = AtomicInteger(200)
    private val body = AtomicReference("paths: []\n")
    private val clock = ConfiguratorTestClock()

    private val url: String
        get() = "http://127.0.0.1:${server.address.port}/configurator.yml"

    @BeforeTest
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/configurator.yml") { exchange ->
            requests.incrementAndGet()
            val bytes = body.get().toByteArray()
            exchange.sendResponseHeaders(status.get(), bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterTest
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun `separate cache directories retain their own downloaded content`() {
        val firstDirectory = directory.resolve("first/configurators")
        val secondDirectory = directory.resolve("second/configurators")
        body.set("paths: []\n# first\n")
        assertEquals(body.get(), RemoteConfiguratorCache(localDownloader, firstDirectory).load(url))
        body.set("paths: []\n# second\n")
        assertEquals(body.get(), RemoteConfiguratorCache(localDownloader, secondDirectory).load(url))
        server.stop(0)

        assertEquals(
            "paths: []\n# first\n",
            RemoteConfiguratorCache(localDownloader, firstDirectory).load(url),
        )
        assertEquals(
            "paths: []\n# second\n",
            RemoteConfiguratorCache(localDownloader, secondDirectory).load(url),
        )
        assertEquals(2, requests.get())
    }

    @Test
    fun `concurrent starts download once and fresh instances reuse disk content`() {
        val cache = cache()

        assertEquals(List(24) { body.get() }, concurrently { cache.load(url) })
        assertEquals(1, requests.get())
        server.stop(0)
        assertEquals(body.get(), cache().load(url))
        assertEquals(1, requests.get())
        Files.list(directory).use { files ->
            val cachedFiles = files.toList()
            assertEquals(1, cachedFiles.size)
            assertTrue(cachedFiles.single().fileName.toString().matches(Regex("[a-f0-9]{64}\\.yml")))
        }
    }

    @Test
    fun `expired memory and disk entries refresh once for concurrent starts`() {
        val cache = cache()
        cache.load(url)
        clock.advance(Duration.ofMinutes(10))
        body.set("paths: []\n# updated\n")

        assertEquals(List(24) { body.get() }, concurrently { cache.load(url) })
        assertEquals(2, requests.get())
        assertEquals(body.get(), cache().load(url))
        assertEquals(2, requests.get())
    }

    @Test
    fun `an expired disk entry is refreshed after restart`() {
        cache().load(url)
        clock.advance(Duration.ofMinutes(11))
        body.set("paths: []\n# after restart\n")

        assertEquals(body.get(), cache().load(url))
        assertEquals(2, requests.get())
    }

    @Test
    fun `cache keys include the full URL and query`() {
        val cache = cache()
        val first = cache.load("$url?version=1")
        body.set("paths: []\n# version two\n")

        assertEquals(body.get(), cache.load("$url?version=2"))
        assertEquals(first, cache.load("$url?version=1"))
        assertEquals(2, requests.get())
    }

    @Test
    fun `HTTP failures are shared briefly then retried without caching the error body`() {
        status.set(503)
        val cache = cache()
        concurrently {
            val failure = assertFailsWith<HttpTransferException> { cache.load(url) }
            assertTrue(failure.message.orEmpty().contains("HTTP 503"))
        }
        assertEquals(1, requests.get())
        Files.list(directory).use { assertEquals(0, it.count()) }

        clock.advance(Duration.ofSeconds(30))
        status.set(200)
        assertEquals(body.get(), cache.load(url))
        assertEquals(2, requests.get())
    }

    @Test
    fun `a failed refresh falls back to the copy on disk and tries again later`() {
        val original = cache().load(url)
        clock.advance(Duration.ofMinutes(10))
        status.set(500)
        body.set("upstream failure")
        // A new instance, like after a restart, has only the copy on disk.
        val restartedCache = cache()

        val fallback = restartedCache.load(url)
        val fallbackWithinRetryDelay = restartedCache.load(url)
        clock.advance(Duration.ofSeconds(30))
        status.set(200)
        body.set("paths: [] # refreshed\n")
        val refreshed = restartedCache.load(url)

        assertEquals(original, fallback)
        assertEquals(original, fallbackWithinRetryDelay)
        assertEquals("paths: [] # refreshed\n", refreshed)
        assertEquals(3, requests.get())
    }

    // The query can hold a secret such as a token.
    @Test
    fun `the warning about the older copy names the URL with its path but without the query`() {
        val urlWithToken = "$url?token=secret"
        cache().load(urlWithToken)
        clock.advance(Duration.ofMinutes(10))
        status.set(500)

        val warnings = captureWarnings { cache().load(urlWithToken) }

        val warning = warnings.single()
        assertContains(warning, "$url,")
        assertFalse("secret" in warning, warning)
    }

    @Test
    fun `the error about an empty configurator names the URL with its path but without the query`() {
        body.set("   ")
        val urlWithToken = "$url?token=secret"

        val failure = assertFailsWith<IllegalArgumentException> { cache().load(urlWithToken) }

        assertEquals("Remote configurator from $url is empty", failure.message)
    }

    @Test
    fun `the error about a URL that isn't valid quotes no part of it`() {
        val invalidUrlWithToken = "https://example.com/config uration.yml?token=secret"

        val failure = assertFailsWith<IllegalArgumentException> { cache().load(invalidUrlWithToken) }

        assertEquals("A configurator URL is not a valid URL", failure.message)
        assertEquals(null, failure.cause)
    }

    @Test
    fun `follows HTTP redirects`() {
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/configurator.yml")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        val cache = cache()
        val redirect = "http://127.0.0.1:${server.address.port}/redirect"

        assertEquals(body.get(), cache.load(redirect))
        assertEquals(body.get(), cache.load(redirect))
        assertEquals(1, requests.get())
    }

    @Test
    fun `rejects empty responses and unsupported URL schemes`() {
        body.set("   ")
        val cache = cache()

        assertFailsWith<IllegalArgumentException> { cache.load(url) }
        assertFailsWith<IllegalArgumentException> { cache.load("file:///tmp/config.yml") }
        assertFailsWith<IllegalArgumentException> { cache.load("ftp://example.com/config.yml") }
        Files.list(directory).use { assertEquals(0, it.count()) }
    }

    @Test
    fun `refuses configurators on private addresses unless the host is trusted`() {
        val cache = RemoteConfiguratorCache(testDownloader(), directory, clock = clock)

        assertFailsWith<HttpTransferException> { cache.load(url) }
        assertFailsWith<HttpTransferException> { cache.load(url.replace("http://", "https://")) }
        assertEquals(0, requests.get())
    }

    private val localDownloader = testDownloader("127.0.0.1")

    // The warnings RemoteConfiguratorCache logs while [block] runs.
    private fun captureWarnings(block: () -> Unit): List<String> {
        val logger = LogManager.getLogger(RemoteConfiguratorCache::class.java) as Logger
        val appender = WarningAppender()
        appender.start()
        logger.addAppender(appender)
        try {
            block()
            return appender.messages.toList()
        } finally {
            logger.removeAppender(appender)
            appender.stop()
        }
    }

    private class WarningAppender : AbstractAppender("warnings", null, null, true, Property.EMPTY_ARRAY) {
        val messages = CopyOnWriteArrayList<String>()

        override fun append(event: LogEvent) {
            if (event.level == Level.WARN) {
                messages.add(event.message.formattedMessage)
            }
        }
    }

    private fun cache(): RemoteConfiguratorCache = RemoteConfiguratorCache(
        localDownloader,
        directory,
        clock = clock,
    )

    private fun <T> concurrently(action: () -> T): List<T> {
        val ready = CountDownLatch(24)
        val start = CountDownLatch(1)
        return Executors.newVirtualThreadPerTaskExecutor().use { executor ->
            val results = List(24) {
                executor.submit<T> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    action()
                }
            }
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS))
            } finally {
                start.countDown()
            }
            results.map { it.get(10, TimeUnit.SECONDS) }
        }
    }
}
