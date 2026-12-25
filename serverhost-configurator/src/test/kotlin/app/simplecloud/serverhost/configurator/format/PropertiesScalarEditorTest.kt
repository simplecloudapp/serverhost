package app.simplecloud.serverhost.configurator.format

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PropertiesScalarEditorTest {

    @Test
    fun `replaces values after every separator style`() {
        val content = "# comment\na=1\n  b : 2\nc 3\nd\t=\t4\n"

        val rendered = PropertiesScalarEditor.render(
            content,
            mapOf(listOf("a") to "w", listOf("b") to "x", listOf("c") to "y", listOf("d") to "z"),
        )

        assertEquals("# comment\na=w\n  b : x\nc y\nd\t=\tz\n", rendered)
    }

    @Test
    fun `escapes the value`() {
        assertEquals(
            "a=\\ lead inner \\\\ \\t\\n\\r\\f\n",
            PropertiesScalarEditor.render("a=1\n", mapOf(listOf("a") to " lead inner \\ \t\n\r\u000c")),
        )
    }

    @Test
    fun `keeps CRLF line endings`() {
        assertEquals("a=x\r\nb=2\r\n", PropertiesScalarEditor.render("a=1\r\nb=2\r\n", mapOf(listOf("a") to "x")))
    }

    @Test
    fun `matches the key literally`() {
        assertEquals("axb=1\na.b=x\n", PropertiesScalarEditor.render("axb=1\na.b=2\n", mapOf(listOf("a.b") to "x")))
    }

    @Test
    fun `returns null for missing, duplicate or continued keys`() {
        assertNull(PropertiesScalarEditor.render("a=1\n", mapOf(listOf("b") to "x")))
        assertNull(PropertiesScalarEditor.render("a=1\na=2\n", mapOf(listOf("a") to "x")))
        assertNull(PropertiesScalarEditor.render("a=1\\\n  2\n", mapOf(listOf("a") to "x")))
        assertEquals("a=x\n", PropertiesScalarEditor.render("a=1\\\\\n", mapOf(listOf("a") to "x")))
    }

    @Test
    fun `applies values in order on the already rendered content`() {
        assertEquals(
            "a=b=x\n",
            PropertiesScalarEditor.render("a=1\n", mapOf(listOf("a") to "b=1", listOf("a=b") to "x")),
        )
    }

    @Test
    fun `rejects paths that are not a single key`() {
        assertFailsWith<IllegalArgumentException> {
            PropertiesScalarEditor.render("a=1\n", mapOf(listOf("a", "b") to "x"))
        }
        assertFailsWith<IllegalArgumentException> {
            PropertiesScalarEditor.render("a=1\n", mapOf(emptyList<String>() to "x"))
        }
    }
}
