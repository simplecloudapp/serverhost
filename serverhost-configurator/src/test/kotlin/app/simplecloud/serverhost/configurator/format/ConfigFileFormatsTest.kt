package app.simplecloud.serverhost.configurator.format

import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfigFileFormatsTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `properties store the string form of every value and keep other keys`() {
        val file = directory.resolve("server.properties")
        file.writeText("existing=kept\nnumber=1\n")
        val data = yaml("text: value\nnumber: 42\nflag: true\nlist: [1, two]\n")

        PropertiesFormat.write(data, file.toFile())

        val expected = mapOf(
            listOf("existing") to "kept",
            listOf("text") to "value",
            listOf("number") to "42",
            listOf("flag") to "true",
            listOf("list") to "[1, two]",
        )
        assertEquals(expected, PropertiesFormat.readValues(file.readText()))
    }

    @Test
    fun `properties leave out keys without a value and reject mappings naming the key`() {
        val file = directory.resolve("server.properties")
        file.writeText("motd=kept\n")

        PropertiesFormat.write(yaml("motd:\nport: 25565\n"), file.toFile())
        val failure = assertFailsWith<IllegalArgumentException> {
            PropertiesFormat.write(yaml("table:\n  a: b\n"), file.toFile())
        }

        val expected = mapOf(listOf("motd") to "kept", listOf("port") to "25565")
        assertEquals(expected, PropertiesFormat.readValues(file.readText()))
        assertEquals(
            "The properties value of 'table' is a mapping; a properties file holds single values",
            failure.message,
        )
    }

    @Test
    fun `toml keeps value types and merges into existing tables`() {
        val file = directory.resolve("config.toml")
        file.writeText("# comment\nother = \"kept\"\n\n[table]\nkept = 1\n")
        val data = yaml("text: value\nnumber: 42\nflag: true\nlist: [1, two]\ntable:\n  nested: 1.5\n")

        TomlFormat.write(data, file.toFile())

        val written = file.readText()
        val expected = mapOf(
            listOf("other") to "kept",
            listOf("text") to "value",
            listOf("number") to "42",
            listOf("flag") to "true",
            listOf("list", "0") to "1",
            listOf("list", "1") to "two",
            listOf("table", "kept") to "1",
            listOf("table", "nested") to "1.5",
        )
        assertEquals(expected, TomlFormat.readValues(written))
        assertTrue(written.contains("number = 42"), written)
        assertTrue(written.contains("flag = true"), written)
        assertTrue(written.contains("# comment"), written)
    }

    @Test
    fun `yaml merges the entries of a list of maps by index and keeps the rest of the file`() {
        val file = directory.resolve("config.yml")
        file.writeText(
            "listeners:\n" +
                "- host: 0.0.0.0:1\n  proxy_protocol: true\n  motd: kept\n" +
                "- host: 0.0.0.0:2\n" +
                "other: kept\n",
        )
        val data = yaml("listeners:\n- host: 0.0.0.0:25565\n  max_players: 20\n")

        YamlFormat.write(data, file.toFile())

        val expected = mapOf(
            listOf("listeners", "0", "host") to "0.0.0.0:25565",
            listOf("listeners", "0", "max_players") to "20",
            listOf("listeners", "0", "proxy_protocol") to "true",
            listOf("listeners", "0", "motd") to "kept",
            listOf("listeners", "1", "host") to "0.0.0.0:2",
            listOf("other") to "kept",
        )
        assertEquals(expected, YamlFormat.readValues(file.readText()))
    }

    @Test
    fun `json merges the entries of a list of maps by index and keeps the rest of the file`() {
        val file = directory.resolve("config.json")
        file.writeText("""{"listeners": [{"host": "0.0.0.0:1", "motd": "kept"}, {"host": "0.0.0.0:2"}]}""")
        val data = yaml("listeners:\n- host: 0.0.0.0:25565\n")

        JsonFormat.write(data, file.toFile())

        val expected = mapOf(
            listOf("listeners", "0", "host") to "0.0.0.0:25565",
            listOf("listeners", "0", "motd") to "kept",
            listOf("listeners", "1", "host") to "0.0.0.0:2",
        )
        assertEquals(expected, JsonFormat.readValues(file.readText()))
    }

    @Test
    fun `yaml replaces a list of plain values`() {
        val file = directory.resolve("config.yml")
        file.writeText("priorities:\n- a\n- b\n- c\n")
        val data = yaml("priorities:\n- x\n")

        YamlFormat.write(data, file.toFile())

        val expected = mapOf(listOf("priorities", "0") to "x")
        assertEquals(expected, YamlFormat.readValues(file.readText()))
    }

    @Test
    fun `yaml replaces a list of plain values with a list of maps`() {
        val file = directory.resolve("config.yml")
        file.writeText("servers:\n- a\n- b\n")
        val data = yaml("servers:\n- name: x\n")

        YamlFormat.write(data, file.toFile())

        val expected = mapOf(listOf("servers", "0", "name") to "x")
        assertEquals(expected, YamlFormat.readValues(file.readText()))
    }

    @Test
    fun `yaml keeps the existing value where the data is empty`() {
        val file = directory.resolve("config.yml")
        file.writeText("motd: custom\npriorities:\n- a\n- b\nlisteners:\n- host: 0.0.0.0:1\n")
        val data = yaml("motd: ''\npriorities: []\nlisteners: []\n")

        YamlFormat.write(data, file.toFile())

        val expected = mapOf(
            listOf("motd") to "custom",
            listOf("priorities", "0") to "a",
            listOf("priorities", "1") to "b",
            listOf("listeners", "0", "host") to "0.0.0.0:1",
        )
        assertEquals(expected, YamlFormat.readValues(file.readText()))
    }

    @Test
    fun `text writes its data and rejects data that isn't text`() {
        val file = directory.resolve("motd.txt").toFile()

        TextFormat.write(yaml("Hello"), file)
        val failure = assertFailsWith<IllegalArgumentException> { TextFormat.write(yaml("a: b"), file) }

        assertEquals("Hello", file.readText())
        assertEquals("The data of a TXT file must be text", failure.message)
    }

    @Test
    fun `formats that can't parse the content read no values`() {
        assertNull(YamlFormat.readValues("a: [broken"))
        assertNull(JsonFormat.readValues("{broken"))
        assertNull(TomlFormat.readValues("[broken"))
        assertNull(PropertiesFormat.readValues("key=\\uXYZW"))
    }

    private fun yaml(text: String): ConfigurationNode = YamlConfigurationLoader.builder().buildAndLoadString(text)
}
