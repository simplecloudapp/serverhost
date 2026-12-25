package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TomlScalarEditorTest {

    private fun renderStrings(content: String, values: Map<List<String>, String>): String? =
        TomlScalarEditor.render(content, values.mapValues { (_, value) -> ScalarValue.Text(value) })

    @Test
    fun `replaces values in tables and keeps comments and layout`() {
        val content = """
            # comment
            title = "x" # trailing
            [server]
            port = 25565
            "quoted.key" = 'v'
            [ server . inner ]
            name = "a # b"
        """.trimIndent()

        val rendered = renderStrings(
            content,
            mapOf(
                listOf("title") to "t",
                listOf("server", "port") to "1",
                listOf("server", "quoted.key") to "q",
                listOf("server", "inner", "name") to "n",
            ),
        )

        assertEquals(
            """
            # comment
            title = "t" # trailing
            [server]
            port = "1"
            "quoted.key" = "q"
            [ server . inner ]
            name = "n"
            """.trimIndent(),
            rendered,
        )
    }

    @Test
    fun `resolves dotted keys relative to the current table`() {
        val content = "[t]\na.b = 1\nsite.\"google.com\" = true\n"

        val rendered = renderStrings(
            content,
            mapOf(listOf("t", "a", "b") to "x", listOf("t", "site", "google.com") to "y"),
        )

        assertEquals("[t]\na.b = \"x\"\nsite.\"google.com\" = \"y\"\n", rendered)
    }

    @Test
    fun `numbers arrays of tables and their nested tables`() {
        val content = """
            [[servers]]
            name = "a"
            [[servers]]
            name = "b"
            [servers.meta]
            x = 1
            [[servers.ports]]
            p = 1
            [[servers.ports]]
            p = 2
            [[servers]]
            [servers.ports]
            q = 3
        """.trimIndent()

        val rendered = renderStrings(
            content,
            mapOf(
                listOf("servers", "1", "name") to "n",
                listOf("servers", "1", "meta", "x") to "m",
                listOf("servers", "1", "ports", "1", "p") to "p",
                listOf("servers", "2", "ports", "q") to "q",
            ),
        )

        assertEquals(
            """
            [[servers]]
            name = "a"
            [[servers]]
            name = "n"
            [servers.meta]
            x = "m"
            [[servers.ports]]
            p = 1
            [[servers.ports]]
            p = "p"
            [[servers]]
            [servers.ports]
            q = "q"
            """.trimIndent(),
            rendered,
        )
    }

    @Test
    fun `replaces a whole inline table but cannot reach inside it`() {
        val content = "point = { x = 1, y = 2 }\n"

        assertEquals("point = \"v\"\n", renderStrings(content, mapOf(listOf("point") to "v")))
        assertNull(renderStrings(content, mapOf(listOf("point", "x") to "v")))
    }

    @Test
    fun `keeps CRLF and replaces only the first occurrence`() {
        assertEquals(
            "a = \"x\"\r\na = 2\r\n",
            renderStrings("a = 1\r\na = 2\r\n", mapOf(listOf("a") to "x")),
        )
    }

    @Test
    fun `escapes control characters as unicode escapes`() {
        assertEquals(
            "a = \"\\u0001\\u009f\\b\\f\\\"\"\n",
            renderStrings("a = 1\n", mapOf(listOf("a") to "\u0001\u009f\b\u000c\"")),
        )
    }

    @Test
    fun `returns null for missing paths, empty paths and multi-line values`() {
        assertNull(renderStrings("a = 1\n", mapOf(listOf("b") to "x")))
        assertNull(renderStrings("a = 1\n", mapOf(emptyList<String>() to "x")))
        assertNull(renderStrings("a = \"\"\"\nx\n\"\"\"\n", mapOf(listOf("a") to "x")))
        assertNull(renderStrings("a = '''x'''\n", mapOf(listOf("a") to "x")))
    }

    @Test
    fun `returns null for a malformed table header even after every value was found`() {
        assertNull(renderStrings("a = 1\n[bad key]\n", mapOf(listOf("a") to "x")))
        assertNull(renderStrings("a = 1\n[[a..b]]\n", mapOf(listOf("a") to "x")))
    }

    @Test
    fun `leaves settings inside multi-line strings to the TOML parser`() {
        val content = "text = \"\"\"\nport = 1\n\"\"\"\nport = 2\n"

        assertNull(renderStrings(content, mapOf(listOf("port") to "x")))
    }
}
