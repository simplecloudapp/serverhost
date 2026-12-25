package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.configurator.format.JsonFormat
import app.simplecloud.serverhost.configurator.format.PropertiesFormat
import app.simplecloud.serverhost.configurator.format.TomlFormat
import app.simplecloud.serverhost.configurator.format.YamlFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfiguratorFileValuesTest {

    @Test
    fun `YAML follows the complete path when different keys have the same spelling`() {
        val path = listOf("1", "timeout")
        for (prefix in listOf("1: {other: 2}\n'1': ", "'1': {other: 2}\n1: ")) {
            val template = prefix + "{timeout: '{{env.TIMEOUT}}'}\nslots: [null, 1]\n"
            val rendered = ConfiguratorFileValues.renderWithValues(
                template,
                ConfiguratorType.YML,
                mapOf(path to ScalarValue.Integer(-1)),
            )
            assertEquals(prefix + "{timeout: -1}\nslots: [null, 1]\n", rendered)
        }
    }

    @Test
    fun `YAML refuses to replace two distinct values with the same manifest path`() {
        val path = listOf("1", "timeout")
        val template = "1: {timeout: 2}\n'1': {timeout: '{{env.TIMEOUT}}'}\nother: 3\n"
        assertEquals(mapOf(listOf("other") to "3"), YamlFormat.readValues(template))
        val rendered = ConfiguratorFileValues.renderWithValues(
            template,
            ConfiguratorType.YML,
            mapOf(path to ScalarValue.Integer(-1)),
        )
        assertNull(rendered)
    }

    @Test
    fun `writes typed values unquoted in YAML, JSON and TOML`() {
        val values = mapOf(
            listOf("port") to ScalarValue.Integer(6380),
            listOf("enabled") to ScalarValue.Bool(true),
            listOf("chance") to ScalarValue.Decimal(1.0E10),
        )
        val templates = mapOf(
            ConfiguratorType.YML to "port: '{{a}}' # comment\nenabled: '{{b}}'\nchance: '{{c}}'\n",
            ConfiguratorType.TOML to "port = '{{a}}' # comment\nenabled = '{{b}}'\nchance = '{{c}}'\n",
            ConfiguratorType.JSON to
                "{\n  \"port\": \"{{a}}\",\n  \"enabled\": \"{{b}}\",\n  \"chance\": \"{{c}}\"\n}\n",
        )
        val expected = mapOf(
            ConfiguratorType.YML to "port: 6380 # comment\nenabled: true\nchance: 10000000000.0\n",
            ConfiguratorType.TOML to "port = 6380 # comment\nenabled = true\nchance = 10000000000.0\n",
            ConfiguratorType.JSON to "{\n  \"port\": 6380,\n  \"enabled\": true,\n  \"chance\": 1.0E10\n}\n",
        )
        for ((type, template) in templates) {
            assertEquals(expected.getValue(type), ConfiguratorFileValues.renderWithValues(template, type, values))
        }
    }

    @Test
    fun `JSON keeps its indentation and null settings when rewritten`() {
        val json = "{\n  \"host\": \"{{h}}\",\n  \"timeout\": null,\n  \"motd\": \"<b>&</b>\"\n}\n"
        val rendered = ConfiguratorFileValues.renderWithValues(
            json,
            ConfiguratorType.JSON,
            mapOf(listOf("host") to ScalarValue.Text("a\"b")),
        )
        assertEquals("{\n  \"host\": \"a\\\"b\",\n  \"timeout\": null,\n  \"motd\": \"<b>&</b>\"\n}\n", rendered)
    }

    @Test
    fun `renders semantic placeholder views for supported structured formats`() {
        for (case in structuredCases()) {
            val view = renderText(
                case.content,
                case.type,
                mapOf(
                    case.usernamePath to "{{ secrets.username }}",
                    case.databasePath to "{{ secrets.database }}",
                ),
            )

            assertNotNull(view, case.fileName)
            val values = assertNotNull(case.type.format.readValues(view), case.fileName)
            assertEquals("{{ secrets.username }}", values[case.usernamePath], case.fileName)
            assertEquals("{{ secrets.database }}", values[case.databasePath], case.fileName)
        }
    }

    @Test
    fun `serializes arbitrary secret values without changing their meaning`() {
        val secret = "single' double\" slash\\ newline\ncarriage\rreturn\ttab"

        for (case in structuredCases()) {
            val rendered = renderText(
                content = case.content,
                type = case.type,
                values = mapOf(case.usernamePath to secret),
            )

            assertNotNull(rendered, case.fileName)
            val values = assertNotNull(case.type.format.readValues(rendered), case.fileName)
            assertEquals(secret, values[case.usernamePath], case.fileName)
        }
    }

    @Test
    fun `renders complete text file placeholder view`() {
        val view = renderText(
            "admin",
            ConfiguratorType.TXT,
            mapOf(emptyList<String>() to "{{ secrets.VELOCITY_SECRET }}"),
        )

        assertEquals("{{ secrets.VELOCITY_SECRET }}", view)
    }

    @Test
    fun `preserves properties comments and ordering without generated timestamps`() {
        val content = "# Keep this comment\nusername = admin\ndatabase=admin\n"

        val view = renderText(
            content,
            ConfiguratorType.PROPERTIES,
            mapOf(listOf("database") to "{{ secrets.database }}"),
        )

        assertEquals(
            "# Keep this comment\nusername = admin\ndatabase={{ secrets.database }}\n",
            view,
        )
    }

    @Test
    fun `does not rewrite ambiguous properties files`() {
        val content = "# keep\ntoken=first\ntoken=second\n"

        val rendered = renderText(
            content,
            ConfiguratorType.PROPERTIES,
            mapOf(listOf("token") to "rotated"),
        )

        assertNull(rendered)
    }

    @Test
    fun `preserves comments while replacing structured values`() {
        val cases = listOf(
            Triple(ConfiguratorType.YML, "# keep-yaml\npassword: admin\n", listOf("password")),
            Triple(ConfiguratorType.TOML, "# keep-toml\npassword = \"admin\"\n", listOf("password")),
        )

        for ((type, content, path) in cases) {
            val rendered = assertNotNull(
                renderText(content, type, mapOf(path to "rotated")),
                type.name,
            )

            assertTrue(rendered.contains("# keep-"), type.name)
            assertEquals("rotated", type.format.readValues(rendered)?.get(path), type.name)
        }
    }

    @Test
    fun `preserves yaml layout and inline comments for nested values`() {
        val content =
            "# credentials\r\n" +
                "credentials:\r\n" +
                "  username: admin  # user\r\n" +
                "  database: admin\r\n" +
                "enabled: true\r\n"

        val rendered = renderText(
            content,
            ConfiguratorType.YML,
            mapOf(
                listOf("credentials", "username") to "root",
                listOf("credentials", "database") to "service",
            ),
        )

        assertEquals(
            "# credentials\r\n" +
                "credentials:\r\n" +
                "  username: \"root\"  # user\r\n" +
                "  database: \"service\"\r\n" +
                "enabled: true\r\n",
            rendered,
        )
    }

    @Test
    fun `preserves yaml comments below a section key with a comment`() {
        val content = "# proxy\nproxies: # forwarding\n  velocity:   \n    secret: admin # rotate\n"

        val rendered = renderText(
            content,
            ConfiguratorType.YML,
            mapOf(listOf("proxies", "velocity", "secret") to "root"),
        )

        assertEquals("# proxy\nproxies: # forwarding\n  velocity:   \n    secret: \"root\" # rotate\n", rendered)
    }

    @Test
    fun `preserves toml tables layout and inline comments`() {
        val content =
            "# credentials\n" +
                "[credentials]\n" +
                "username = \"admin\" # user\n" +
                "database = \"admin\"\n" +
                "enabled = true\n"

        val rendered = renderText(
            content,
            ConfiguratorType.TOML,
            mapOf(
                listOf("credentials", "username") to "root",
                listOf("credentials", "database") to "service",
            ),
        )

        assertEquals(
            "# credentials\n" +
                "[credentials]\n" +
                "username = \"root\" # user\n" +
                "database = \"service\"\n" +
                "enabled = true\n",
            rendered,
        )
    }

    @Test
    fun `updates scalar values inside toml arrays`() {
        val content = """
            [[users]]
            name = "{{ secrets.username }}"

            [[users]]
            name = "guest"
        """.trimIndent()

        val rendered = renderText(
            content,
            ConfiguratorType.TOML,
            mapOf(listOf("users", "0", "name") to "admin"),
        )

        assertNotNull(rendered)
        assertEquals(
            "admin",
            ConfiguratorType.TOML.format.readValues(rendered)
                ?.get(listOf("users", "0", "name")),
        )
    }

    @Test
    fun `serializes arbitrary scalar values inside inline toml arrays`() {
        val content = "users = [{ name = \"{{ secrets.username }}\" }, { name = \"guest\" }]"
        val secret = "quote\" slash\\ newline\n"

        val rendered = renderText(
            content,
            ConfiguratorType.TOML,
            mapOf(listOf("users", "0", "name") to secret),
        )

        assertNotNull(rendered)
        assertEquals(
            secret,
            ConfiguratorType.TOML.format.readValues(rendered)
                ?.get(listOf("users", "0", "name")),
        )
    }

    @Test
    fun `reads semantic paths of nested toml tables and arrays`() {
        val content = """
            title = "server"
            port = 25565
            ratio = 0.5
            enabled = true
            names = ["a", "b"]
            matrix = [[1, 2], [3]]
            inline = { key = "value", nested = { deep = 1 } }

            [table]
            "quoted.key" = "x"

            [table.child]
            value = "y"

            [[servers]]
            name = "lobby"

            [[servers]]
            name = "game"
            ports = [1, 2]
        """.trimIndent()
        val expected = mapOf(
            listOf("title") to "server",
            listOf("port") to "25565",
            listOf("ratio") to "0.5",
            listOf("enabled") to "true",
            listOf("names", "0") to "a",
            listOf("names", "1") to "b",
            listOf("matrix", "0", "0") to "1",
            listOf("matrix", "0", "1") to "2",
            listOf("matrix", "1", "0") to "3",
            listOf("inline", "key") to "value",
            listOf("inline", "nested", "deep") to "1",
            listOf("table", "quoted.key") to "x",
            listOf("table", "child", "value") to "y",
            listOf("servers", "0", "name") to "lobby",
            listOf("servers", "1", "name") to "game",
            listOf("servers", "1", "ports", "0") to "1",
            listOf("servers", "1", "ports", "1") to "2",
        )
        assertEquals(expected, TomlFormat.readValues(content))
    }

    @Test
    fun `reads semantic paths of yaml json and properties`() {
        val yaml = "name: lobby\nports: [1, 2]\nnested:\n  enabled: true\n  empty: null\n  list:\n    - key: value\n"
        val json = """{"name":"lobby","ports":[1,2],"nested":{"enabled":true,"empty":null,"list":[{"key":"value"}]}}"""
        val expected = mapOf(
            listOf("name") to "lobby",
            listOf("ports", "0") to "1",
            listOf("ports", "1") to "2",
            listOf("nested", "enabled") to "true",
            listOf("nested", "list", "0", "key") to "value",
        )
        assertEquals(expected, YamlFormat.readValues(yaml))
        assertEquals(expected, JsonFormat.readValues(json))
        assertEquals(
            mapOf(listOf("a") to "1", listOf("b") to "two words"),
            PropertiesFormat.readValues("a=1\nb = two words\n"),
        )
        assertEquals(mapOf(emptyList<String>() to "scalar"), YamlFormat.readValues("scalar"))
        assertNull(TomlFormat.readValues("[broken"))
    }

    @Test
    fun `rewrites multiline TOML strings and list entries in TOML, YAML and JSON`() {
        // Multi-line strings make the TOML editor give up, so the file is parsed, changed and written again.
        val toml = "multi = \"\"\"\nline\"\"\"\n[[users]]\nname = \"admin\"\nroles = [\"a\", \"b\"]\n"
        val rendered = assertNotNull(
            renderText(
                toml,
                ConfiguratorType.TOML,
                mapOf(listOf("multi") to "single", listOf("users", "0", "roles", "1") to "c"),
            ),
        )
        assertEquals(
            mapOf(
                listOf("multi") to "single",
                listOf("users", "0", "name") to "admin",
                listOf("users", "0", "roles", "0") to "a",
                listOf("users", "0", "roles", "1") to "c",
            ),
            ConfiguratorType.TOML.format.readValues(rendered),
        )

        val yaml = "users:\n  - admin\n  - guest\n"
        val renderedYaml = assertNotNull(
            renderText(yaml, ConfiguratorType.YML, mapOf(listOf("users", "1") to "root")),
        )
        assertEquals(
            mapOf(listOf("users", "0") to "admin", listOf("users", "1") to "root"),
            ConfiguratorType.YML.format.readValues(renderedYaml),
        )

        val json = """{"users":[{"name":"admin"}]}"""
        val renderedJson = assertNotNull(
            renderText(
                json,
                ConfiguratorType.JSON,
                mapOf(listOf("users", "0", "name") to "root"),
            ),
        )
        assertEquals(
            mapOf(listOf("users", "0", "name") to "root"),
            ConfiguratorType.JSON.format.readValues(renderedJson),
        )
    }

    @Test
    fun `does not render values for paths that don't exist`() {
        for ((type, content) in listOf(
            ConfiguratorType.YML to "name: lobby\n",
            ConfiguratorType.JSON to """{"name":"lobby"}""",
            ConfiguratorType.TOML to "name = \"lobby\"\n",
            ConfiguratorType.PROPERTIES to "name=lobby\n",
        )) {
            assertNull(
                renderText(content, type, mapOf(listOf("missing") to "x")),
                type.name,
            )
        }
        assertNull(
            renderText("a", ConfiguratorType.TXT, mapOf(listOf("a") to "x")),
        )
    }

    private fun structuredCases(): List<StructuredConfiguratorFileCase> = listOf(
        StructuredConfiguratorFileCase(
            fileName = "credentials.yml",
            type = ConfiguratorType.YML,
            content = "credentials:\n  username: admin\n  database: admin\n",
            usernamePath = listOf("credentials", "username"),
            databasePath = listOf("credentials", "database"),
        ),
        StructuredConfiguratorFileCase(
            fileName = "credentials.json",
            type = ConfiguratorType.JSON,
            content = """{"credentials":{"username":"admin","database":"admin"}}""",
            usernamePath = listOf("credentials", "username"),
            databasePath = listOf("credentials", "database"),
        ),
        StructuredConfiguratorFileCase(
            fileName = "credentials.toml",
            type = ConfiguratorType.TOML,
            content = "[credentials]\nusername = \"admin\"\ndatabase = \"admin\"\n",
            usernamePath = listOf("credentials", "username"),
            databasePath = listOf("credentials", "database"),
        ),
        StructuredConfiguratorFileCase(
            fileName = "credentials.properties",
            type = ConfiguratorType.PROPERTIES,
            content = "username=admin\ndatabase=admin\n",
            usernamePath = listOf("username"),
            databasePath = listOf("database"),
        ),
    )

    private fun renderText(content: String, type: ConfiguratorType, values: Map<List<String>, String>): String? {
        val textValues = values.mapValues { (_, value) -> ScalarValue.Text(value) }
        return ConfiguratorFileValues.renderWithValues(content, type, textValues)
    }
}
