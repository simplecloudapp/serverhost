package app.simplecloud.serverhost.workflows.util

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.spongepowered.configurate.BasicConfigurationNode

class ConfigurationUtilsTest {

    @Test
    fun `translateString replaces templates and keeps unknown ones`() {
        // Create a test configuration
        val configNode = BasicConfigurationNode.root()
        configNode.node("vars").node("serverDir").set("/path/to/server")
        configNode.node("vars").node("port").set(25565)
        configNode.node("vars").node("enabled").set(true)

        // Test simple variable replacement
        val input1 = "Server directory: {{ vars.serverDir }}"
        val expected1 = "Server directory: /path/to/server"
        assertEquals(expected1, ConfigurationUtils.translateString(input1, configNode))

        // Test multiple variables
        val input2 = "Server at {{ vars.serverDir }} on port {{ vars.port }}"
        val expected2 = "Server at /path/to/server on port 25565"
        assertEquals(expected2, ConfigurationUtils.translateString(input2, configNode))

        // Test with non-existent variable
        val input3 = "Unknown: {{ vars.unknown }}"
        val expected3 = "Unknown: {{ vars.unknown }}"
        assertEquals(expected3, ConfigurationUtils.translateString(input3, configNode))

        // Test with no variables
        val input4 = "Plain text with no variables"
        assertEquals(input4, ConfigurationUtils.translateString(input4, configNode))

        // Test with nested configuration
        val nestedConfig = BasicConfigurationNode.root()
        nestedConfig.node("server").node("properties").node("directory").set("/nested/path")

        val input5 = "Nested path: {{ server.properties.directory }}"
        val expected5 = "Nested path: /nested/path"
        assertEquals(expected5, ConfigurationUtils.translateString(input5, nestedConfig))
    }

    @Test
    fun `translateString uses the default only for a missing path`() {
        val configNode = BasicConfigurationNode.root()
        configNode.node("runtime", "dynamic-ports", "voicechat").set(24_455)
        configNode.node("runtime", "enabled").set(false)
        configNode.node("runtime", "retries").set(0)

        assertEquals(
            "24455",
            ConfigurationUtils.translateString(
                "{{ runtime.dynamic-ports.voicechat || 24454 }}",
                configNode,
            ),
        )
        assertEquals(
            "24454",
            ConfigurationUtils.translateString(
                "{{ runtime.dynamic-ports.query || 24454 }}",
                configNode,
            ),
        )
        assertEquals(
            "voice chat",
            ConfigurationUtils.translateString(
                "{{ runtime.label || 'voice chat' }}",
                configNode,
            ),
        )
        assertEquals("false", ConfigurationUtils.translateString("{{ runtime.enabled || true }}", configNode))
        assertEquals("0", ConfigurationUtils.translateString("{{ runtime.retries || 3 }}", configNode))
    }

    @Test
    fun `translateNode translates every string value`() {
        // Create a context configuration with variables
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars").node("serverDir").set("/path/to/server")
        contextNode.node("vars").node("port").set(25565)
        contextNode.node("vars").node("enabled").set(true)
        contextNode.node("vars").node("playerName").set("TestPlayer")

        // Create a source configuration with variables to translate
        val sourceNode = BasicConfigurationNode.root()

        // Test simple string translation
        sourceNode.node("server").node("directory").set("{{ vars.serverDir }}")
        sourceNode.node("server").node("port").set("{{ vars.port }}")
        sourceNode.node(
            "server",
        ).node("welcomeMessage").set("Welcome {{ vars.playerName }} to server at {{ vars.serverDir }}")

        // Test mixed content (some with variables, some without)
        sourceNode.node("server").node("name").set("MyServer")
        sourceNode.node("server").node("maxPlayers").set(100)
        sourceNode.node("server").node("enabled").set("{{ vars.enabled }}")

        // Test nested structure
        sourceNode.node("database").node("url").set("jdbc:mysql://localhost:3306/{{ vars.playerName }}_db")
        sourceNode.node("database").node("timeout").set(30)

        // Test list with variables
        val commandsList = listOf(
            "say Welcome {{ vars.playerName }}!",
            "tp {{ vars.playerName }} 0 64 0",
            "give {{ vars.playerName }} diamond 1",
        )
        sourceNode.node("commands").set(commandsList)

        // Translate the node
        val translatedNode = ConfigurationUtils.translateNode(sourceNode, contextNode)

        // Verify simple string translations
        assertEquals("/path/to/server", translatedNode.node("server").node("directory").string)
        assertEquals("25565", translatedNode.node("server").node("port").string)
        assertEquals(
            "Welcome TestPlayer to server at /path/to/server",
            translatedNode.node("server").node("welcomeMessage").string,
        )

        // Verify mixed content (untranslated values should remain unchanged)
        assertEquals("MyServer", translatedNode.node("server").node("name").string)
        assertEquals(100, translatedNode.node("server").node("maxPlayers").int)
        assertEquals("true", translatedNode.node("server").node("enabled").string)

        // Verify nested structure
        assertEquals(
            "jdbc:mysql://localhost:3306/TestPlayer_db",
            translatedNode.node("database").node("url").string,
        )
        assertEquals(30, translatedNode.node("database").node("timeout").int)

        // Verify list translation
        val translatedCommands = translatedNode.node("commands").childrenList()
        assertEquals(3, translatedCommands.size)
        assertEquals("say Welcome TestPlayer!", translatedCommands[0].string)
        assertEquals("tp TestPlayer 0 64 0", translatedCommands[1].string)
        assertEquals("give TestPlayer diamond 1", translatedCommands[2].string)
    }

    @Test
    fun `translateNode keeps templates without a value`() {
        // Create a context configuration
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars").node("existing").set("value")

        // Create a source configuration with non-existent variables
        val sourceNode = BasicConfigurationNode.root()
        sourceNode.node("test").node("existing").set("{{ vars.existing }}")
        sourceNode.node("test").node("nonExistent").set("{{ vars.nonExistent }}")
        sourceNode.node("test").node("mixed").set("Prefix {{ vars.nonExistent }} suffix")

        // Translate the node
        val translatedNode = ConfigurationUtils.translateNode(sourceNode, contextNode)

        // Verify that existing variables are translated
        assertEquals("value", translatedNode.node("test").node("existing").string)

        // Verify that non-existent variables remain unchanged
        assertEquals("{{ vars.nonExistent }}", translatedNode.node("test").node("nonExistent").string)
        assertEquals("Prefix {{ vars.nonExistent }} suffix", translatedNode.node("test").node("mixed").string)
    }

    @Test
    fun `translateNode of an empty node is empty`() {
        // Create context and empty source nodes
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars").node("test").set("value")

        val sourceNode = BasicConfigurationNode.root()

        // Translate empty node
        val translatedNode = ConfigurationUtils.translateNode(sourceNode, contextNode)

        // Verify that the result is also empty
        assertTrue(translatedNode.childrenMap().isEmpty())
    }

    @Test
    fun `conditions compare values and combine with and and or`() {
        // Create a test configuration
        val configNode = BasicConfigurationNode.root()
        configNode.node("vars").node("serverDir").set("/path/to/server")
        configNode.node("vars").node("port").set(25565)
        configNode.node("vars").node("enabled").set(true)
        configNode.node("vars").node("count").set(10)
        configNode.node("runtime").node("persistent").set(false)
        configNode.node("runtime").node("properties").node("backup-into-cache").set("false")

        // Test equality condition
        assertTrue(Conditions.evaluate("{{ vars.port }} == 25565", configNode))
        assertFalse(Conditions.evaluate("{{ vars.port }} == 8080", configNode))

        // Test inequality condition
        assertTrue(Conditions.evaluate("{{ vars.port }} != 8080", configNode))
        assertFalse(Conditions.evaluate("{{ vars.port }} != 25565", configNode))

        // Test greater than condition
        assertTrue(Conditions.evaluate("{{ vars.count }} > 5", configNode))
        assertFalse(Conditions.evaluate("{{ vars.count }} > 15", configNode))

        // Test less than condition
        assertTrue(Conditions.evaluate("{{ vars.count }} < 15", configNode))
        assertFalse(Conditions.evaluate("{{ vars.count }} < 5", configNode))

        // Test greater than or equal condition
        assertTrue(Conditions.evaluate("{{ vars.count }} >= 10", configNode))
        assertTrue(Conditions.evaluate("{{ vars.count }} >= 5", configNode))
        assertFalse(Conditions.evaluate("{{ vars.count }} >= 15", configNode))

        // Test less than or equal condition
        assertTrue(Conditions.evaluate("{{ vars.count }} <= 10", configNode))
        assertTrue(Conditions.evaluate("{{ vars.count }} <= 15", configNode))
        assertFalse(Conditions.evaluate("{{ vars.count }} <= 5", configNode))

        // Test boolean condition
        assertTrue(Conditions.evaluate("{{ vars.enabled }}", configNode))
        assertTrue(Conditions.evaluate("{{ vars.enabled }} == true", configNode))

        // Test with non-existent variable
        assertFalse(Conditions.evaluate("{{ vars.unknown }} == true", configNode))

        // Test exists(...) conditions
        assertTrue(Conditions.evaluate("exists(runtime.properties.backup-into-cache)", configNode))
        assertTrue(
            Conditions.evaluate("exists('{{ runtime.properties.backup-into-cache }}')", configNode),
        )
        assertFalse(Conditions.evaluate("exists(runtime.properties.unknown)", configNode))
        assertTrue(Conditions.evaluate("!exists(runtime.properties.unknown)", configNode))
        assertFalse(Conditions.evaluate("!exists(runtime.properties.backup-into-cache)", configNode))

        // Test value(path, default) and logical operators
        assertFalse(
            Conditions.evaluate(
                "{{ runtime.persistent }} == true && {{ vars.enabled }} == true",
                configNode,
            ),
        )
        assertTrue(
            Conditions.evaluate(
                "{{ runtime.persistent }} == false && {{ vars.enabled }} == true",
                configNode,
            ),
        )
        assertTrue(
            Conditions.evaluate("value(runtime.properties.missing-flag, true) == true", configNode),
        )
        assertTrue(
            Conditions.evaluate(
                "value(runtime.properties.backup-into-cache, true) == false",
                configNode,
            ),
        )
        assertFalse(
            Conditions.evaluate(
                "{{ runtime.persistent }} == false && value(runtime.properties.backup-into-cache, true) == true",
                configNode,
            ),
        )
    }

    @Test
    fun `conditions strip the quotes of compared values`() {
        // Create a test configuration
        val configNode = BasicConfigurationNode.root()
        configNode.node("runtime").node("software").set("aspaper")
        configNode.node("vars").node("name").set("TestServer")

        // Test equality with single quotes (GitHub Actions style)
        assertTrue(Conditions.evaluate("{{ runtime.software }} == 'aspaper'", configNode))
        assertFalse(Conditions.evaluate("{{ runtime.software }} == 'paper'", configNode))

        // Test equality with double quotes
        assertTrue(Conditions.evaluate("{{ runtime.software }} == \"aspaper\"", configNode))
        assertFalse(Conditions.evaluate("{{ runtime.software }} == \"paper\"", configNode))

        // Test inequality with quotes
        assertTrue(Conditions.evaluate("{{ runtime.software }} != 'paper'", configNode))
        assertFalse(Conditions.evaluate("{{ runtime.software }} != 'aspaper'", configNode))

        // Test with quotes on both sides
        assertTrue(Conditions.evaluate("'aspaper' == '{{ runtime.software }}'", configNode))

        // Test without quotes (should still work)
        assertTrue(Conditions.evaluate("{{ runtime.software }} == aspaper", configNode))

        // Test with string containing spaces
        configNode.node("vars").node("message").set("hello world")
        assertTrue(Conditions.evaluate("{{ vars.message }} == 'hello world'", configNode))
        assertTrue(Conditions.evaluate("{{ vars.message }} == \"hello world\"", configNode))
    }

    @Test
    fun translateNodeKeepsNestedListsAndScalarTypes() {
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars", "name").set("lobby")
        val sourceNode = BasicConfigurationNode.root()
        sourceNode.node("entries").appendListNode().set("{{ vars.name }}")
        sourceNode.node("entries").appendListNode().also {
            it.appendListNode().set("{{ vars.name }}-a")
            it.appendListNode().set(2)
        }
        sourceNode.node("entries").appendListNode().set(true)
        sourceNode.node("server", "ports").set(listOf(25565, 25566))
        sourceNode.node("server", "motd").set("{{ vars.name }}")
        sourceNode.node("empty-list").set(emptyList<String>())
        sourceNode.node("empty-map").set(emptyMap<String, String>())
        sourceNode.node("ratio").set(0.5)

        val translated = ConfigurationUtils.translateNode(sourceNode, contextNode)

        val entries = translated.node("entries").childrenList()
        assertEquals(3, entries.size)
        assertEquals("lobby", entries[0].raw())
        assertEquals(listOf("lobby-a", 2), entries[1].childrenList().map { it.raw() })
        assertEquals(true, entries[2].raw())
        assertEquals(listOf(25565, 25566), translated.node("server", "ports").childrenList().map { it.raw() })
        assertEquals("lobby", translated.node("server", "motd").raw())
        assertTrue(translated.node("empty-list").isList)
        assertTrue(translated.node("empty-list").childrenList().isEmpty())
        assertTrue(translated.node("empty-map").virtual())
        assertEquals(0.5, translated.node("ratio").raw())
    }

    @Test
    fun translateNodeTranslatesListAndScalarRoots() {
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars", "name").set("lobby")
        val listRoot = BasicConfigurationNode.root().also {
            it.appendListNode().set("{{ vars.name }}")
            it.appendListNode().set(listOf("{{ vars.name }}!"))
        }

        val translatedList = ConfigurationUtils.translateNode(listRoot, contextNode)
        val translatedString = ConfigurationUtils.translateNode(
            BasicConfigurationNode.root().set("{{ vars.name }}"),
            contextNode,
        )
        val translatedNumber = ConfigurationUtils.translateNode(BasicConfigurationNode.root().set(7), contextNode)

        assertEquals("lobby", translatedList.childrenList()[0].raw())
        assertEquals("lobby!", translatedList.childrenList()[1].childrenList()[0].raw())
        assertEquals("lobby", translatedString.raw())
        assertEquals(7, translatedNumber.raw())
    }

    @Test
    fun translateNodeTranslatesMapsInsideLists() {
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars", "name").set("lobby")
        val sourceNode = BasicConfigurationNode.root()
        sourceNode.node("servers").appendListNode().also {
            it.node("name").set("{{ vars.name }}")
            it.node("port").set(25565)
        }

        val translated = ConfigurationUtils.translateNode(sourceNode, contextNode)

        assertEquals("lobby", translated.node("servers").childrenList()[0].node("name").string)
        assertEquals(25565, translated.node("servers").childrenList()[0].node("port").raw())
    }

    @Test
    fun translateNodeKeepsEveryListElementInPlace() {
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars", "name").set("lobby")
        val sourceNode = BasicConfigurationNode.root()
        sourceNode.node("entries").set(
            listOf(
                mapOf("a" to "{{ vars.name }}"),
                emptyMap<String, String>(),
                emptyList<String>(),
                mapOf("b" to 2),
            ),
        )

        val translated = ConfigurationUtils.translateNode(sourceNode, contextNode)

        val entries = translated.node("entries").childrenList()
        assertEquals(4, entries.size)
        assertEquals("lobby", entries[0].node("a").string)
        assertTrue(entries[1].isMap)
        assertTrue(entries[1].childrenMap().isEmpty())
        assertTrue(entries[2].isList)
        assertTrue(entries[2].childrenList().isEmpty())
        assertEquals(2, entries[3].node("b").raw())
    }

    @Test
    fun translateStringRendersMapsAndListsWithTheirChildren() {
        val contextNode = BasicConfigurationNode.root()
        contextNode.node("vars", "map", "key").set("value")
        contextNode.node("vars", "list").set(listOf("a", "b"))
        contextNode.node("vars", "number").set(3)

        assertEquals(
            "map=${contextNode.node("vars", "map").childrenMap()}",
            ConfigurationUtils.translateString("map={{ vars.map }}", contextNode),
        )
        assertEquals(
            "list=${contextNode.node("vars", "list").childrenList()}",
            ConfigurationUtils.translateString("list={{ vars.list }}", contextNode),
        )
        assertEquals("number=3", ConfigurationUtils.translateString("number={{ vars.number }}", contextNode))
        assertEquals(
            "{{ vars.map.key.deeper }}",
            ConfigurationUtils.translateString("{{ vars.map.key.deeper }}", contextNode),
        )
        assertEquals("fallback", ConfigurationUtils.translateString("{{ vars.missing || 'fallback' }}", contextNode))
        assertEquals("{{ vars.missing || }}", ConfigurationUtils.translateString("{{ vars.missing || }}", contextNode))
    }

    @Test
    fun `conditions handle value defaults and values that are not numbers`() {
        val configNode = BasicConfigurationNode.root()
        configNode.node("vars", "count").set(10)
        configNode.node("vars", "fallback").set(4)
        configNode.node("vars", "name").set("lobby")

        assertTrue(Conditions.evaluate("value(vars.missing, {{ vars.fallback }}) == 4", configNode))
        assertTrue(Conditions.evaluate("value({{ vars.count }}, 0) == 10", configNode))
        assertTrue(Conditions.evaluate("value('', 5) == 5", configNode))
        assertFalse(Conditions.evaluate("{{ vars.name }} > 5", configNode))
        assertFalse(Conditions.evaluate("{{ vars.name }} < 5", configNode))
        assertFalse(Conditions.evaluate("{{ vars.name }} >= 5", configNode))
        assertFalse(Conditions.evaluate("{{ vars.name }} <= 5", configNode))
        assertTrue(Conditions.evaluate("FALSE || TRUE", configNode))
        assertFalse(Conditions.evaluate("something", configNode))
        assertFalse(Conditions.evaluate("exists('')", configNode))
        assertTrue(Conditions.evaluate("exists( vars . count )", configNode))
    }

    @Test
    fun `a default value inside a template is read as the default and not as or`() {
        val configNode = BasicConfigurationNode.root()
        configNode.node("runtime", "properties", "other").set("value")
        val condition = "{{ runtime.properties.backup || true }} == true"

        val withoutProperty = Conditions.evaluate(condition, configNode)
        configNode.node("runtime", "properties", "backup").set(false)
        val withPropertyFalse = Conditions.evaluate(condition, configNode)

        assertTrue(withoutProperty)
        assertFalse(withPropertyFalse)
    }

    @Test
    fun `or and and outside templates still combine conditions`() {
        val configNode = BasicConfigurationNode.root()
        configNode.node("runtime", "name").set("lobby")

        assertTrue(Conditions.evaluate("{{ runtime.name }} == other || {{ runtime.name || x }} == lobby", configNode))
        assertFalse(Conditions.evaluate("{{ runtime.name }} == lobby && {{ runtime.missing || y }} == x", configNode))
    }

    @Test
    fun `paths skip blank segments and a template without a path stays as written`() {
        val configNode = BasicConfigurationNode.root()
        configNode.node("runtime", "name").set("lobby")

        assertEquals("lobby", ConfigurationPaths.nodeAt(configNode, "runtime..name").string)
        assertEquals("lobby", ConfigurationUtils.translateString("{{ runtime. name }}", configNode))
        assertEquals("{{ . }}", ConfigurationUtils.translateString("{{ . }}", configNode))
        assertEquals(configNode, ConfigurationPaths.nodeAt(configNode, " "))
    }
}
