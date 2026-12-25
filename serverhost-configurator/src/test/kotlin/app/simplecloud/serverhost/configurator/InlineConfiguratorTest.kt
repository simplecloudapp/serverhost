package app.simplecloud.serverhost.configurator

import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class InlineConfiguratorTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `inline definitions preserve types merge existing values and remain reusable`() {
        val node = YamlConfigurationLoader.builder().buildAndLoadString(
            """
            requires:
              dynamic-ports:
                voice-chat: 24454
            paths:
              - path: config.yml
                type: YML
                data:
                  enabled: false
                  players: 42
                  values: [1, 2, 3]
                  secret: "%forwarding-secret%"
                  name: "{{ runtime.name }}"
            """.trimIndent(),
        )
        val original = node.copy()
        val file = directory.resolve("config.yml")
        file.writeText("preserved: original\nenabled: true\n")
        val executor = testConfiguratorExecutor(directory)
        val secret = "quoted \"value\"\nwith a newline"
        val config = executor.loadConfig(node, emptyMap(), secret)
        assertEquals(mapOf("voice-chat" to 24454), config.requires.dynamicPorts)

        for (name in listOf("Lobby-1", "Lobby-2")) {
            val templates = TestTemplates(mapValue = { value -> value.replace("{{ runtime.name }}", name) })
            executor.configurate(config, directory.toFile(), replace = true, templates, jarProvider = { null })
            val written = YamlConfigurationLoader.builder().path(file).build().load()
            assertFalse(written.node("enabled").boolean)
            assertEquals(42, written.node("players").raw())
            assertEquals(listOf(1, 2, 3), written.node("values").getList(Int::class.javaObjectType))
            assertEquals(secret, written.node("secret").string)
            assertEquals(name, written.node("name").string)
            assertEquals("original", written.node("preserved").string)
        }
        assertEquals(original, node)
        assertEquals("{{ runtime.name }}", config.operations.single().data.node("name").string)
    }

    @Test
    fun `replace false skips existing files in inline definitions`() {
        val file = directory.resolve("message.txt")
        file.writeText("keep this")
        val node = YamlConfigurationLoader.builder().buildAndLoadString(
            """
            paths:
              - path: message.txt
                type: TXT
                data: replace this
            """.trimIndent(),
        )
        val executor = testConfiguratorExecutor(directory)
        val config = executor.loadConfig(node, emptyMap(), "unused")

        val mappedValues = executor.configurate(config, directory.toFile(), replace = false, TestTemplates()) { null }

        assertEquals(emptyList(), mappedValues)
        assertEquals("keep this", file.readText())
    }
}
