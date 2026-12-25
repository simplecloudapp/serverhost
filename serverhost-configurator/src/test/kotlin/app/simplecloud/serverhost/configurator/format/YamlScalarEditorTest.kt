package app.simplecloud.serverhost.configurator.format

import app.simplecloud.serverhost.configurator.ScalarValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YamlScalarEditorTest {

    private fun renderStrings(content: String, values: Map<List<String>, String>): String? =
        YamlScalarEditor.render(content, values.mapValues { (_, value) -> ScalarValue.Text(value) })

    @Test
    fun `replaces nested scalars and keeps comments and layout`() {
        val content = """
            # header
            server:
              host: "localhost" # the host
              port: 25565
            other: value
        """.trimIndent()

        val rendered = renderStrings(
            content,
            mapOf(listOf("server", "host") to "a\"b", listOf("server", "port") to "1"),
        )

        assertEquals(
            """
            # header
            server:
              host: "a\"b" # the host
              port: "1"
            other: value
            """.trimIndent(),
            rendered,
        )
    }

    @Test
    fun `follows indentation when keys are dedented`() {
        val content = "a:\n  b:\n    c: 1\n  d: 2\ne: 3\n"

        val rendered = renderStrings(
            content,
            mapOf(listOf("a", "b", "c") to "x", listOf("a", "d") to "y", listOf("e") to "z"),
        )

        assertEquals("a:\n  b:\n    c: \"x\"\n  d: \"y\"\ne: \"z\"\n", rendered)
    }

    @Test
    fun `keeps CRLF and a trailing carriage return out of the value`() {
        assertEquals("a: 1\r\nb: \"x\"\r\n", renderStrings("a: 1\r\nb: 2\r\n", mapOf(listOf("b") to "x")))
        assertEquals("a: \"x\"\r", renderStrings("a: 1\r", mapOf(listOf("a") to "x")))
    }

    @Test
    fun `treats hashes inside quotes or words as part of the value`() {
        assertEquals(
            "a: \"n\" # c\nb: \"m\"\n",
            renderStrings(
                "a: \"x # \\\" y\" # c\nb: x#y\n",
                mapOf(listOf("a") to "n", listOf("b") to "m"),
            ),
        )
    }

    @Test
    fun `reads quoted keys and colons inside quoted keys`() {
        val content = "'it''s': 1\n\"q:x\": 2\nplain-key_1: 3\n"

        val rendered = renderStrings(
            content,
            mapOf(listOf("it's") to "a", listOf("q:x") to "b", listOf("plain-key_1") to "c"),
        )

        assertEquals("'it''s': \"a\"\n\"q:x\": \"b\"\nplain-key_1: \"c\"\n", rendered)
    }

    @Test
    fun `replaces only the first occurrence of a path`() {
        assertEquals("a: \"x\"\na: 2\n", renderStrings("a: 1\na: 2\n", mapOf(listOf("a") to "x")))
    }

    @Test
    fun `skips comments, document markers and blank lines`() {
        val content = "---\n# a: 1\n\n   \na: 2\n"

        assertEquals("---\n# a: 1\n\n   \na: \"x\"\n", renderStrings(content, mapOf(listOf("a") to "x")))
    }

    @Test
    fun `escapes control characters as unicode escapes`() {
        assertEquals(
            "a: \"\\u0001\\u007f\\t\\n\\r\\\\\"\n",
            renderStrings("a: 1\n", mapOf(listOf("a") to "\u0001\u007f\t\n\r\\")),
        )
    }

    @Test
    fun `returns null for missing paths and collections`() {
        assertNull(renderStrings("a: 1\n", mapOf(listOf("b") to "x")))
        assertNull(renderStrings("a: 1\n", mapOf(emptyList<String>() to "x")))
        assertNull(renderStrings("a:\n  b: 1\n", mapOf(listOf("a") to "x")))
    }

    @Test
    fun `returns the content unchanged without values`() {
        assertEquals("a: 1\n", renderStrings("a: 1\n", emptyMap()))
    }

    @Test
    fun `opens a section for a key followed only by spaces or a comment`() {
        assertEquals("a: \nb: \"x\"\n", renderStrings("a: \nb: 1\n", mapOf(listOf("b") to "x")))
        assertEquals(
            "a:   \n  b: \"x\"\n",
            renderStrings("a:   \n  b: 1\n", mapOf(listOf("a", "b") to "x")),
        )
        assertEquals(
            "a: # c\n  b: \"x\" # d\n",
            renderStrings("a: # c\n  b: 1 # d\n", mapOf(listOf("a", "b") to "x")),
        )
        assertNull(renderStrings("a: # c\n  b: 1\n", mapOf(listOf("b") to "x")))
    }

    @Test
    fun `returns null for a key without a value`() {
        assertNull(renderStrings("a: # c\n", mapOf(listOf("a") to "x")))
        assertNull(renderStrings("a:   \n", mapOf(listOf("a") to "x")))
    }
}
