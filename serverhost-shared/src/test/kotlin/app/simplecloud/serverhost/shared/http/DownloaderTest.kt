package app.simplecloud.serverhost.shared.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class DownloaderTest {

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val fileRequests = AtomicInteger()

    private val port: Int
        get() = server.address.port

    // The test server only listens on loopback, so it can only be reached through the trusted hosts escape hatch.
    private val trusted = downloader(HttpPolicy(trustedHosts = setOf("127.0.0.1")))

    @BeforeTest
    fun startServer() {
        server.createContext("/file.jar") { exchange ->
            fileRequests.incrementAndGet()
            respond(exchange, 200, "server jar")
        }
        server.start()
    }

    @AfterTest
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun `downloads from trusted hosts over HTTP and follows redirects on them`(@TempDir directory: Path) {
        redirect("/redirect", "/file.jar")
        val file = directory.resolve("cache/file.jar")

        trusted.download("http://127.0.0.1:$port/redirect", file.toFile())

        assertEquals("server jar", file.readText())
        assertEquals("server jar", trusted.downloadBytes("http://127.0.0.1:$port/file.jar", 1024).decodeToString())
        Files.list(file.parent).use { files ->
            assertEquals(listOf("file.jar"), files.map { it.fileName.toString() }.toList())
        }
    }

    @Test
    fun `downloaded files get the default permissions instead of owner-only ones`(@TempDir directory: Path) {
        assumeTrue("posix" in FileSystems.getDefault().supportedFileAttributeViews())
        val file = directory.resolve("file.jar")
        val reference = Files.createFile(directory.resolve("reference"))

        trusted.download("http://127.0.0.1:$port/file.jar", file.toFile())

        assertEquals(Files.getPosixFilePermissions(reference), Files.getPosixFilePermissions(file))
    }

    @Test
    fun `refuses plain HTTP to hosts that are not trusted`() {
        val failure = assertFailsWith<HttpTransferException> {
            downloader(HttpPolicy(trustedHosts = emptySet())).downloadBytes("http://127.0.0.1:$port/file.jar", 1024)
        }

        assertContains(failure.message.orEmpty(), "only HTTPS is allowed")
        assertEquals(0, fileRequests.get())
    }

    @Test
    fun `refuses HTTPS to loopback by literal address, shorthand literal and host name`() {
        val urls = listOf("127.0.0.1", "127.1", "localhost").map { host -> "https://$host:$port/file.jar" }
        for (url in urls) {
            val failure =
                assertFailsWith<HttpTransferException>(url) {
                    downloader(HttpPolicy(trustedHosts = emptySet())).downloadBytes(url, 1024)
                }
            assertContains(failure.message.orEmpty(), "not a public address", message = url)
            assertContains(failure.message.orEmpty(), "TRUSTED_HTTP_HOSTS", message = url)
        }
        assertEquals(0, fileRequests.get())
    }

    @Test
    fun `refuses redirects to private addresses`() {
        redirect("/metadata", "https://169.254.169.254/latest/meta-data/")
        redirect("/loopback", "https://localhost:$port/file.jar")

        for (path in listOf("/metadata", "/loopback")) {
            val failure = assertFailsWith<HttpTransferException>(path) {
                trusted.downloadBytes("http://127.0.0.1:$port$path", 1024)
            }
            assertContains(failure.message.orEmpty(), "not a public address", message = path)
        }
        assertEquals(0, fileRequests.get())
    }

    @Test
    fun `refuses redirects that downgrade to plain HTTP`() {
        redirect("/downgrade", "http://localhost:$port/file.jar")

        val failure = assertFailsWith<HttpTransferException> {
            trusted.downloadBytes("http://127.0.0.1:$port/downgrade", 1024)
        }

        assertContains(failure.message.orEmpty(), "only HTTPS is allowed")
        assertEquals(0, fileRequests.get())
    }

    @Test
    fun `stops after too many redirects`() {
        val redirects = AtomicInteger()
        server.createContext("/loop") { exchange ->
            redirects.incrementAndGet()
            exchange.responseHeaders.add("Location", "/loop")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }

        val failure = assertFailsWith<HttpTransferException> {
            trusted.downloadBytes("http://127.0.0.1:$port/loop", 1024)
        }

        assertContains(failure.message.orEmpty(), "redirected more than")
        assertEquals(Downloader.MAX_REDIRECTS + 1, redirects.get())
    }

    @Test
    fun `the timeout covers the whole download, not each redirect hop`() {
        // Every hop finishes well within the timeout, but the three hops together do not.
        for ((path, next) in listOf("/slow-1" to "/slow-2", "/slow-2" to "/slow-3", "/slow-3" to "/file.jar")) {
            server.createContext(path) { exchange ->
                Thread.sleep(300)
                exchange.responseHeaders.add("Location", next)
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
        }
        val slow = downloader(HttpPolicy(trustedHosts = setOf("127.0.0.1"), downloadTimeout = Duration.ofMillis(700)))

        assertFailsWith<HttpTransferException> { slow.downloadBytes("http://127.0.0.1:$port/slow-1", 1024) }
        assertEquals(0, fileRequests.get())
    }

    @Test
    fun `enforces the size limit with and without a content length and leaves no file behind`(
        @TempDir directory: Path,
    ) {
        val limited = downloader(HttpPolicy(trustedHosts = setOf("127.0.0.1"), maxDownloadBytes = 5))
        server.createContext("/chunked.jar") { exchange ->
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write("server jar".toByteArray()) }
        }

        for (path in listOf("/file.jar", "/chunked.jar")) {
            val file = directory.resolve("cache/${path.removePrefix("/")}")
            val failure = assertFailsWith<HttpTransferException>(path) {
                limited.download("http://127.0.0.1:$port$path", file.toFile())
            }
            assertContains(failure.message.orEmpty(), "larger than the limit", message = path)
            assertFalse(Files.exists(file), path)
        }
        Files.list(directory.resolve("cache")).use { assertEquals(0, it.count()) }
        // Exactly at the limit is fine.
        assertEquals("server jar", trusted.downloadBytes("http://127.0.0.1:$port/file.jar", 10).decodeToString())
    }

    @Test
    fun `a failure after a redirect names the URL that failed`() {
        val limited = downloader(HttpPolicy(trustedHosts = setOf("127.0.0.1"), maxDownloadBytes = 5))
        redirect("/redirect", "/file.jar")

        val failure = assertFailsWith<HttpTransferException> {
            limited.downloadBytes("http://127.0.0.1:$port/redirect", 1024)
        }

        assertContains(failure.message.orEmpty(), "Download from http://127.0.0.1:$port/file.jar is larger")
    }

    @Test
    fun `reports HTTP errors, connection failures and invalid URLs as transfer failures`() {
        server.createContext("/missing.jar") { exchange -> respond(exchange, 404, "not found") }

        val notFound = assertFailsWith<HttpTransferException> {
            trusted.downloadBytes("http://127.0.0.1:$port/missing.jar", 1024)
        }
        assertContains(notFound.message.orEmpty(), "HTTP 404")
        val unknownHost = assertFailsWith<HttpTransferException> {
            downloader(HttpPolicy(trustedHosts = setOf("unknown.invalid")))
                .downloadBytes("http://unknown.invalid/file.jar", 1024)
        }
        assertContains(unknownHost.message.orEmpty(), "unknown.invalid")
        assertFailsWith<HttpTransferException> { trusted.downloadBytes("ftp://127.0.0.1/file.jar", 1024) }
        assertFailsWith<HttpTransferException> { trusted.downloadBytes("not a url", 1024) }
    }

    @Test
    fun `a failure names the download's path but not its query`() {
        server.createContext("/files/missing.jar") { exchange -> respond(exchange, 404, "not found") }
        val unreachable = downloader(HttpPolicy(trustedHosts = setOf("unknown.invalid")))

        val notFound = assertFailsWith<HttpTransferException> {
            trusted.downloadBytes("http://127.0.0.1:$port/files/missing.jar?token=query-secret", 1024)
        }
        val unknownHost = assertFailsWith<HttpTransferException> {
            unreachable.downloadBytes("http://unknown.invalid/files/plugin.jar?token=query-secret", 1024)
        }

        assertContains(notFound.message.orEmpty(), "http://127.0.0.1:$port/files/missing.jar: HTTP 404")
        assertContains(unknownHost.message.orEmpty(), "Request to http://unknown.invalid/files/plugin.jar failed")
        for (failure in listOf(notFound, unknownHost)) {
            assertFalse("query-secret" in failure.message.orEmpty(), failure.message)
        }
    }

    private fun downloader(policy: HttpPolicy): Downloader = Downloader(GuardedHttpClient(policy))

    private fun redirect(path: String, location: String) {
        server.createContext(path) { exchange ->
            exchange.responseHeaders.add("Location", location)
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
