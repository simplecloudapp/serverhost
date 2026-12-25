package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.configurator.format.TomlFormat
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ConfiguratorExecutorTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `preserves migrated Velocity config across repeated configuration`() {
        configureVelocity("2.9")
    }

    @Test
    fun `leaves future Velocity config versions to Velocity`() {
        configureVelocity("9.42")
    }

    private fun configureVelocity(existingVersion: String) {
        val configurator =
            """
                paths:
                  - path: "velocity.toml"
                    type: "TOML"
                    data:
                      config-version: "%velocity-config-version%"
                      bind: "127.0.0.1:25570"
                      show-max-players: 42
            """.trimIndent()
        val configFile = directory.resolve("velocity.toml")
        configFile.writeText(
            """
                config-version = "$existingVersion"
                bind = "0.0.0.0:25565"
                motd = "Custom MOTD"
                [ping-passthrough]
                version = false
                players = true
                description = true
                favicon = false
                modinfo = true
                [servers]
                lobby = "127.0.0.1:25566"
                try = ["lobby"]
            """.trimIndent(),
        )

        repeat(2) {
            configurateYaml(configurator, directory)

            val content = configFile.readText()
            val configured = assertNotNull(TomlFormat.readValues(content))
            assertEquals(existingVersion, configured[listOf("config-version")])
            assertEquals("127.0.0.1:25570", configured[listOf("bind")])
            assertTrue(content.contains("show-max-players = 42"), content)
            assertEquals("Custom MOTD", configured[listOf("motd")])
            assertTrue(content.contains("players = true"))
            assertTrue(content.contains("version = false"))
            assertTrue(content.contains("lobby = \"127.0.0.1:25566\""))
        }
    }

    @Test
    fun `maps workflow placeholders before loading configurator yaml`() {
        val configurator =
            """
            paths:
              - path: "voicechat-port.txt"
                type: "TXT"
                data: "{{ runtime.server-dir }}"
            """.trimIndent()
        val templates = TestTemplates(
            mapValue = { value -> value.replace("{{ runtime.server-dir }}", "C:\\Simple Cloud\\Lobby") },
        )

        configurateYaml(configurator, directory, templates = templates)

        assertEquals("C:\\Simple Cloud\\Lobby", directory.resolve("voicechat-port.txt").readText())
    }

    @Test
    fun `loads dynamic port requirements from configurator metadata`() {
        val configurator =
            """
            requires:
              dynamic-ports:
                simple-voice-chat: 24454
            paths: []
            """.trimIndent()

        val config = testConfiguratorExecutor(
            directory,
        ).loadConfig(configurator, emptyMap(), "unused")

        assertEquals(mapOf("simple-voice-chat" to 24_454), config.requires.dynamicPorts)
    }

    @Test
    fun `ignores keys it doesn't know, such as the former dependsOn`() {
        val configurator =
            """
            dependsOn: [velocity]
            depends-on: [velocity]
            paths:
              - path: "motd.txt"
                type: "TXT"
                data: "Hello"
            """.trimIndent()

        val config = testConfiguratorExecutor(
            directory,
        ).loadConfig(configurator, emptyMap(), "unused")

        assertEquals(listOf("motd.txt"), config.operations.map { operation -> operation.path })
    }

    @Test
    fun `keeps forwarding secret placeholder as a compatibility alias`() {
        val configurator =
            """
            paths:
              - path: "forwarding.secret"
                type: "TXT"
                data: "%forwarding-secret%"
            """.trimIndent()

        configurateYaml(configurator, directory, forwardingSecret = "network-managed-velocity-secret")

        assertEquals("network-managed-velocity-secret", directory.resolve("forwarding.secret").readText())
    }

    @Test
    fun `reports the semantic destination of a deferred forwarding secret`() {
        val configurator =
            """
            paths:
              - path: "config/paper-global.yml"
                type: "YML"
                data:
                  proxies:
                    velocity:
                      secret: "%forwarding-secret%"
            """.trimIndent()
        val templates = TestTemplates(mapValue = { value -> value.replace("{{ secrets.VELOCITY_SECRET }}", "admin") })

        val mappedValues = configurateYaml(
            configurator,
            directory,
            forwardingSecret = "{{ secrets.VELOCITY_SECRET }}",
            templates = templates,
        )

        val mappedValue = mappedValues.single()
        assertEquals(ConfiguratorType.YML, mappedValue.type)
        assertEquals(listOf("proxies", "velocity", "secret"), mappedValue.configurationPath)
        assertEquals("{{ secrets.VELOCITY_SECRET }}", mappedValue.sourceValue)
        assertEquals("admin", mappedValue.mappedValue)
    }

    @Test
    fun `reports dotted keys at the path their format writes them to`() {
        // night-config splits TOML keys at dots into tables; YAML, JSON and properties keep a dotted key as one key.
        val expectedPaths = mapOf(
            ConfiguratorType.TOML to listOf(
                listOf("networking", "proxy", "velocity", "secret"),
                listOf("networking", "java", "address"),
                listOf("servers", "lobby", "address"),
                listOf("try", "0"),
            ),
            ConfiguratorType.YML to listOf(
                listOf("networking.proxy.velocity.secret"),
                listOf("networking", "java.address"),
                listOf("servers.lobby", "address"),
                listOf("try", "0"),
            ),
            ConfiguratorType.JSON to listOf(
                listOf("networking.proxy.velocity.secret"),
                listOf("networking", "java.address"),
                listOf("servers.lobby", "address"),
                listOf("try", "0"),
            ),
        )
        for ((type, paths) in expectedPaths) {
            val fileName = "config.${type.name.lowercase()}"
            val configurator =
                """
                paths:
                  - path: "$fileName"
                    type: "${type.name}"
                    data:
                      networking.proxy.velocity.secret: "%forwarding-secret%"
                      networking:
                        java.address: "0.0.0.0:25565"
                      servers.lobby:
                        address: "127.0.0.1:25566"
                      try: ["lobby"]
                """.trimIndent()

            val mappedValues =
                configurateYaml(configurator, directory, forwardingSecret = "{{ secrets.VELOCITY_SECRET }}")

            assertEquals(paths, mappedValues.map { mappedValue -> mappedValue.configurationPath }, type.name)
            val written = assertNotNull(type.format.readValues(directory.resolve(fileName).readText()))
            val expectedValues = mappedValues.associate { mappedValue ->
                mappedValue.configurationPath to mappedValue.mappedValue
            }
            assertEquals(expectedValues, written, type.name)
        }
    }

    @Test
    fun `reports a dotted properties key as one key`() {
        val configurator =
            """
            paths:
              - path: "server.properties"
                type: "PROPERTIES"
                data:
                  query.port: "%port%"
            """.trimIndent()

        val mappedValues = configurateYaml(configurator, directory)

        assertEquals(listOf(listOf("query.port")), mappedValues.map { mappedValue -> mappedValue.configurationPath })
        val written = directory.resolve("server.properties").readText()
        assertEquals(mapOf(listOf("query.port") to "%port%"), ConfiguratorType.PROPERTIES.format.readValues(written))
    }

    @Test
    fun `reports unchanged deferred secret values without writing plaintext`() {
        val configurator =
            """
            paths:
              - path: "forwarding.secret"
                type: "TXT"
                data: "%forwarding-secret%"
            """.trimIndent()

        val mappedValues = configurateYaml(configurator, directory, forwardingSecret = "{{ secrets.VELOCITY_SECRET }}")

        assertEquals("{{ secrets.VELOCITY_SECRET }}", directory.resolve("forwarding.secret").readText())
        assertEquals("{{ secrets.VELOCITY_SECRET }}", mappedValues.single().mappedValue)
    }

    @Test
    fun `does not evaluate values for an existing destination when replacement is disabled`() {
        val destination = directory.resolve("existing.txt")
        destination.writeText("server-owned")
        val configurator =
            """
            paths:
              - path: "existing.txt"
                type: "TXT"
                data: "{{ secrets.missing }}"
            """.trimIndent()
        val templates = TestTemplates(
            mapValue = { value ->
                require("{{ secrets.missing }}" !in value) { "Skipped data was evaluated" }
                value
            },
        )

        val mappedValues = configurateYaml(configurator, directory, replace = false, templates = templates)

        assertEquals(emptyList(), mappedValues)
        assertEquals("server-owned", destination.readText())
    }

    @Test
    fun `returns the mapped values of all operations in order`() {
        val configurator =
            """
            paths:
              - path: "first.yml"
                type: "YML"
                data:
                  name: "%group%"
                  ports: ["%port%", 25565]
              - path: "second.txt"
                type: "TXT"
                data: "plain"
            """.trimIndent()
        val templates = TestTemplates(mapValue = { value -> value.uppercase() })

        val mappedValues = configurateYaml(configurator, directory, templates = templates)

        val firstFile = directory.resolve("first.yml").toFile()
        val secondFile = directory.resolve("second.txt").toFile()
        val expected = listOf(
            MappedConfiguratorValue(firstFile, ConfiguratorType.YML, listOf("name"), "%group%", "%GROUP%"),
            MappedConfiguratorValue(firstFile, ConfiguratorType.YML, listOf("ports", "0"), "%port%", "%PORT%"),
            MappedConfiguratorValue(secondFile, ConfiguratorType.TXT, emptyList(), "plain", "PLAIN"),
        )
        assertEquals(expected, mappedValues)
    }

    @Test
    fun `fails at the first operation that can't be written, naming it`() {
        val configurator =
            """
            paths:
              - path: "first.txt"
                type: "TXT"
                data: "written"
              - path: "second.txt"
                type: "TXT"
                data:
                  not: text
              - path: "third.txt"
                type: "TXT"
                data: "never written"
            """.trimIndent()

        val failure = assertFailsWith<ConfiguratorOperationException> { configurateYaml(configurator, directory) }

        assertEquals(
            "Configurator operation 2 (TXT file 'second.txt'): The data of a TXT file must be text",
            failure.message,
        )
        assertEquals("written", directory.resolve("first.txt").readText())
        assertFalse(directory.resolve("second.txt").exists())
        assertFalse(directory.resolve("third.txt").exists())
    }

    @Test
    fun `names the operation whose file can't be written`() {
        val destination = directory.resolve("server")
        destination.resolve("motd.txt").createDirectories()

        val failure = assertFailsWith<ConfiguratorOperationException> {
            configurateYaml(textOperation("motd.txt"), destination)
        }

        val expectedStart = "Configurator operation 1 (TXT file 'motd.txt'): "
        assertTrue(failure.message.orEmpty().startsWith(expectedStart), failure.message)
        assertTrue(failure.cause is IOException, failure.cause.toString())
    }

    @Test
    fun `writes a path with a leading slash below the destination`() {
        val destination = directory.resolve("server")

        configurateYaml(textOperation("/motd.txt"), destination)

        assertEquals("Hello", destination.resolve("motd.txt").readText())
    }

    @Test
    fun `rejects paths that lead outside the destination`() {
        val destination = directory.resolve("server")

        val failure = assertFailsWith<ConfiguratorOperationException> {
            configurateYaml(textOperation("config/../../outside.txt"), destination)
        }

        val expectedStart = "Configurator operation 1 (TXT file 'config/../../outside.txt'): Path must lead to a file below"
        assertTrue(failure.message.orEmpty().startsWith(expectedStart), failure.message)
        assertFalse(directory.resolve("outside.txt").exists())
    }

    @Test
    fun `rejects a path that points at the destination itself`() {
        val destination = directory.resolve("server")

        val failure = assertFailsWith<ConfiguratorOperationException> {
            configurateYaml(textOperation("/"), destination)
        }

        val expectedStart = "Configurator operation 1 (TXT file '/'): Path must lead to a file below"
        assertTrue(failure.message.orEmpty().startsWith(expectedStart), failure.message)
    }

    @Test
    fun `rejects a mapped path that leads outside the destination`() {
        val destination = directory.resolve("server")
        val templates = TestTemplates(mapPath = { path -> path.replace("{{ runtime.dir }}", "..") })

        assertFailsWith<ConfiguratorOperationException> {
            configurateYaml(textOperation("{{ runtime.dir }}/outside.txt"), destination, templates = templates)
        }

        assertFalse(directory.resolve("outside.txt").exists())
    }

    @Test
    fun `follows a symbolic link that leads outside the destination`() {
        val destination = directory.resolve("server").createDirectories()
        val outside = directory.resolve("outside").createDirectories()
        Files.createSymbolicLink(destination.resolve("config"), outside)

        configurateYaml(textOperation("config/motd.txt"), destination)

        assertEquals("Hello", outside.resolve("motd.txt").readText())
    }

    @Test
    fun `follows a symbolic link that stays inside the destination`() {
        val destination = directory.resolve("server").createDirectories()
        val shared = destination.resolve("shared").createDirectories()
        Files.createSymbolicLink(destination.resolve("config"), shared)

        configurateYaml(textOperation("config/motd.txt"), destination)

        assertEquals("Hello", shared.resolve("motd.txt").readText())
    }

    private fun textOperation(path: String): String =
        """
        paths:
          - path: "$path"
            type: "TXT"
            data: "Hello"
        """.trimIndent()
}
