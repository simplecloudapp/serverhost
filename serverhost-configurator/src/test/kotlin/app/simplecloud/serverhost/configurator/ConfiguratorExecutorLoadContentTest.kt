package app.simplecloud.serverhost.configurator

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ConfiguratorExecutorLoadContentTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `loads a local configurator by name`() {
        writeLocalConfigurator("paper", "paths: []")

        val loaded = testConfiguratorExecutor(directory).loadContent("paper")

        assertEquals(LoadedConfigurator("paper", "paths: []"), loaded)
    }

    @Test
    fun `looks up a name with a leading slash below the configurators directory`() {
        writeLocalConfigurator("paper", "paths: []")

        val loaded = testConfiguratorExecutor(directory).loadContent("/paper")

        assertEquals("paths: []", loaded.content)
    }

    @Test
    fun `names the configurator and the file it looked for when a local one is missing`() {
        val error = assertFailsWith<ConfiguratorNotFoundException> {
            testConfiguratorExecutor(directory).loadContent("missing")
        }

        val expectedFile = directory.resolve("configurators/missing.yml").toAbsolutePath().normalize()
        assertEquals("Configurator not found: missing (looked for $expectedFile)", error.message)
    }

    @Test
    fun `rejects a name that leads outside the configurators directory`() {
        directory.resolve("secret.yml").writeText("paths: []")

        val failure = assertFailsWith<IllegalArgumentException> {
            testConfiguratorExecutor(directory).loadContent("../secret")
        }

        assertTrue(failure.message.orEmpty().startsWith("Path must lead to a file below"), failure.message)
    }

    @Test
    fun `rejects URL schemes other than HTTP and HTTPS`() {
        val failure = assertFailsWith<IllegalStateException> {
            testConfiguratorExecutor(directory).loadContent("ftp://example.com/paper.yml")
        }

        assertEquals("Configurator URLs must use HTTP or HTTPS", failure.message)
    }

    @Test
    fun `throws when a remote configurator can't be loaded`() {
        // Private addresses are refused unless the host is trusted, so nothing is sent.
        assertFailsWith<IOException> {
            testConfiguratorExecutor(directory).loadContent("https://127.0.0.1:1/paper.yml")
        }
    }

    // The user info, query and fragment can hold a secret such as a token.
    @Test
    fun `names a remote configurator in messages by its URL without user info, query and fragment`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/paper.yml") { exchange ->
            val bytes = "paths: []".toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { body -> body.write(bytes) }
        }
        server.start()
        val urlWithoutSecrets = "http://127.0.0.1:${server.address.port}/paper.yml"
        val urlWithSecrets = "http://user:password@127.0.0.1:${server.address.port}/paper.yml?token=secret#part"
        val executor = testConfiguratorExecutor(directory, testDownloader("127.0.0.1"))

        val loaded = try {
            executor.loadContent(urlWithSecrets)
        } finally {
            server.stop(0)
        }

        assertEquals(LoadedConfigurator(urlWithoutSecrets, "paths: []"), loaded)
    }

    private fun writeLocalConfigurator(name: String, content: String) {
        val configurators = directory.resolve("configurators").createDirectories()
        configurators.resolve("$name.yml").writeText(content)
    }
}
