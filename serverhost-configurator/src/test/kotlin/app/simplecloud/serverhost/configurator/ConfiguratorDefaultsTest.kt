package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.shared.http.HttpTransferException
import com.electronwill.nightconfig.core.file.CommentedFileConfig
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfiguratorDefaultsTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `initializes arbitrary config from its jar and merges only configured fields`() {
        val defaults = """
            # Software owns its schema version
            schema = "9.42"
            port = 25565
            [network]
            # Keep custom compression settings
            compression = 7
            timeout = 5000
            [future-setting]
            enabled = true
        """.trimIndent()
        val jar = createJar(directory, "defaults/settings.toml", defaults)
        var reads = 0

        repeat(2) {
            configurateYaml(
                configurator,
                directory,
                templates = nestedDirectory,
                jarProvider = {
                    reads++
                    jar
                },
            )
        }

        val configFile = directory.resolve("nested/settings.toml")
        CommentedFileConfig.of(configFile).use { config ->
            config.load()
            assertEquals("9.42", config.get<String>("schema"))
            assertEquals(25570, config.getInt("port"))
            assertEquals(7000, config.getInt("network.timeout"))
            assertEquals(7, config.getInt("network.compression"))
            assertEquals(true, config.get<Boolean>("future-setting.enabled"))
        }
        assertTrue(configFile.readText().contains("# Software owns its schema version"))
        assertTrue(configFile.readText().contains("# Keep custom compression settings"))
        assertEquals(1, reads)
    }

    @Test
    fun `uses user config without loading defaults and preserves nested values`() {
        val configFile = directory.resolve("nested/settings.toml")
        Files.createDirectories(configFile.parent)
        configFile.writeText(
            """
            # User template
            schema = "12.8"
            port = 25565
            motd = "My server"
            [network]
            # User compression
            compression = 3
            timeout = 2000
            """.trimIndent(),
        )

        configurateYaml(
            configurator,
            directory,
            templates = nestedDirectory,
            jarProvider = { error("Existing files must not load defaults") },
        )

        CommentedFileConfig.of(configFile).use { config ->
            config.load()
            assertEquals("12.8", config.get<String>("schema"))
            assertEquals("My server", config.get<String>("motd"))
            assertEquals(25570, config.getInt("port"))
            assertEquals(7000, config.getInt("network.timeout"))
            assertEquals(3, config.getInt("network.compression"))
        }
        assertTrue(configFile.readText().contains("# User template"))
        assertTrue(configFile.readText().contains("# User compression"))
    }

    @Test
    fun `replacement disabled leaves user config untouched`() {
        val configFile = directory.resolve("nested/settings.toml")
        Files.createDirectories(configFile.parent)
        val content = "# User template\nport = 12345\n"
        configFile.writeText(content)

        configurateYaml(
            configurator,
            directory,
            replace = false,
            templates = TestTemplates(
                mapValue = { error("Skipped values must not be evaluated") },
                mapPath = { path -> path.replace("{{ directory }}", "nested") },
            ),
            jarProvider = { error("Existing files must not load defaults") },
        )
        assertEquals(content, configFile.readText())
    }

    @Test
    fun `legacy Velocity templates bootstrap complete defaults without managing versions`() {
        val jar = createJar(directory, "default-velocity.toml", "config-version = \"9.42\"\ncustom-setting = true\n")
        for ((index, placeholder) in listOf(
            "%velocity-config-version%",
            "{{ configurator.velocity-config-version }}",
        ).withIndex()) {
            val configurator =
                """
                paths:
                  - path: "velocity.toml"
                    type: "TOML"
                    data:
                      config-version: "$placeholder"
                      bind: "127.0.0.1:25570"
                """.trimIndent()
            val destination = directory.resolve("server-$index")
            val templates = TestTemplates(
                mapValue = { value ->
                    check("velocity-config-version" !in value)
                    value
                },
            )
            configurateYaml(configurator, destination, templates = templates, jarProvider = { jar })
            CommentedFileConfig.of(destination.resolve("velocity.toml")).use { config ->
                config.load()
                assertEquals("9.42", config.get<String>("config-version"))
                assertEquals(true, config.get<Boolean>("custom-setting"))
                assertEquals("127.0.0.1:25570", config.get<String>("bind"))
            }
        }
    }

    @Test
    fun `downloads defaults when no server jar is supplied`() {
        withHttpResponse(200, "# Complete defaults\nversion = 42\n") { url ->
            val destination = directory.resolve("settings.toml")
            ConfiguratorDefaults.createIfMissing(
                destination.toFile(),
                ConfigDefaults(url, "defaults.toml"),
                localDownloader,
            )
            assertEquals("# Complete defaults\nversion = 42\n", destination.readText())
        }
    }

    @Test
    fun `failed download leaves destination absent`() {
        withHttpResponse(503, "unavailable") { url ->
            val destination = directory.resolve("settings.toml")
            assertFailsWith<HttpTransferException> {
                ConfiguratorDefaults.createIfMissing(destination.toFile(), ConfigDefaults(url), localDownloader)
            }
            assertFalse(Files.exists(destination))
        }
    }

    @Test
    fun `missing resource in supplied jar fails instead of using unrelated defaults`() {
        val jar = createJar(directory, "other.txt", "unrelated")
        val destination = directory.resolve("settings.toml")
        assertFailsWith<IllegalArgumentException> {
            ConfiguratorDefaults.createIfMissing(
                destination.toFile(),
                ConfigDefaults("https://unused.invalid/defaults.toml", "defaults.toml"),
                testDownloader(),
                jarProvider = { jar },
            )
        }
        assertFalse(Files.exists(destination))
    }

    // The operation's path is mapped by [nestedDirectory].
    private val configurator =
        """
            paths:
              - path: "{{ directory }}/settings.toml"
                type: "TOML"
                defaults:
                  jar-entry: "defaults/settings.toml"
                  url: "https://unused.invalid/defaults.toml"
                data:
                  port: 25570
                  network:
                    timeout: 7000
        """.trimIndent()

    private val nestedDirectory = TestTemplates(mapPath = { path -> path.replace("{{ directory }}", "nested") })

    private fun createJar(directory: Path, entry: String, content: String): File {
        val file = directory.resolve("server.jar")
        JarOutputStream(Files.newOutputStream(file)).use { jar ->
            jar.putNextEntry(JarEntry(entry))
            jar.write(content.toByteArray())
            jar.closeEntry()
        }
        return file.toFile()
    }

    @Test
    fun `refuses defaults from private addresses unless the host is trusted`() {
        withHttpResponse(200, "version = 42\n") { url ->
            val destination = directory.resolve("settings.toml")
            assertFailsWith<HttpTransferException> {
                ConfiguratorDefaults.createIfMissing(destination.toFile(), ConfigDefaults(url), testDownloader())
            }
            assertFalse(Files.exists(destination))
        }
    }

    private val localDownloader = testDownloader("127.0.0.1")

    private fun withHttpResponse(status: Int, content: String, test: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/defaults.toml") { exchange ->
            val body = content.toByteArray()
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            test("http://127.0.0.1:${server.address.port}/defaults.toml")
        } finally {
            server.stop(0)
        }
    }
}
