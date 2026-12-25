package app.simplecloud.serverhost.configurator.format

import com.electronwill.nightconfig.core.Config
import com.electronwill.nightconfig.toml.TomlParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TomlTreeEditorTest {

    @Test
    fun `sets values in tables, arrays and arrays of tables`() {
        val config = parse("a = 1\nlist = [1, 2]\n[t]\nb = 'x'\n[[arr]]\nc = 1\n[[arr]]\nc = 2\n")

        TomlTreeEditor.setValue(config, listOf("a"), "A")
        TomlTreeEditor.setValue(config, listOf("list", "1"), "L")
        TomlTreeEditor.setValue(config, listOf("t", "b"), "B")
        TomlTreeEditor.setValue(config, listOf("arr", "1", "c"), "C")

        assertEquals("A", config.get<String>("a"))
        assertEquals(listOf(1, "L"), config.get<List<*>>("list"))
        assertEquals("B", config.get<String>(listOf("t", "b")))
        assertEquals("C", config.get<List<Config>>("arr")[1].get<String>("c"))
        assertEquals(1, config.get<List<Config>>("arr")[0].get<Int>("c"))
    }

    @Test
    fun `treats dots in a segment as part of the key`() {
        val config = parse("\"a.b\" = 1\n")

        TomlTreeEditor.setValue(config, listOf("a.b"), "x")

        assertEquals("x", config.valueMap()["a.b"])
    }

    @Test
    fun `rejects paths that do not exist`() {
        val config = parse("a = 1\nlist = [1]\n[t]\nb = 2\n")

        assertFailsWith<IllegalArgumentException> { TomlTreeEditor.setValue(config, emptyList(), "x") }
        assertFailsWith<IllegalArgumentException> { TomlTreeEditor.setValue(config, listOf("missing"), "x") }
        assertFailsWith<IllegalArgumentException> { TomlTreeEditor.setValue(config, listOf("t", "missing"), "x") }
        assertFailsWith<IllegalArgumentException> { TomlTreeEditor.setValue(config, listOf("missing", "b"), "x") }
        assertFailsWith<IllegalArgumentException> { TomlTreeEditor.setValue(config, listOf("a", "b"), "x") }
        assertFailsWith<NumberFormatException> { TomlTreeEditor.setValue(config, listOf("list", "x"), "x") }
        assertFailsWith<IndexOutOfBoundsException> { TomlTreeEditor.setValue(config, listOf("list", "1"), "x") }
        assertFailsWith<IndexOutOfBoundsException> { TomlTreeEditor.setValue(config, listOf("list", "1", "c"), "x") }
    }

    private fun parse(content: String): Config = TomlParser().parse(content)
}
