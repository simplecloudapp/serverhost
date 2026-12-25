package app.simplecloud.serverhost.runtime.minecraft.plugins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PlainFileNameTest {

    @Test
    fun `a name that would be a path or no name at all isn't plain`() {
        val pathNames = listOf("../escaped.jar", "sub/plugin.jar", "sub\\plugin.jar", "plugin\u0000.jar")
        val names = listOf("", " ", ".", "..") + pathNames

        val plainNames = names.filter { name -> isPlainFileName(name) }

        assertEquals(emptyList(), plainNames)
    }

    @Test
    fun `a file name with dots and spaces inside is plain`() {
        val names = listOf("plugin.jar", "My Plugin 1.2.jar", "..plugin.jar")

        val plainNames = names.filter { name -> isPlainFileName(name) }

        assertEquals(names, plainNames)
    }

    // A release's file name comes from the repository.
    @Test
    fun `a release refuses a file name with NUL`() {
        assertFailsWith<IllegalArgumentException> {
            PluginRelease("https://example.com/plugin.jar", "plugin\u0000.jar", "1.0")
        }
    }
}
