package app.simplecloud.serverhost.runtime.update

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RestartCommandPathTest {

    @Test
    fun `merging PATH entries trims, drops empty entries and keeps the first of duplicates`() {
        val separator = File.pathSeparator

        assertEquals(
            listOf("/a", "/b", "/c").joinToString(separator),
            mergePathEntries(listOf(" /a", "", "/b ", "/a").joinToString(separator), listOf("/b", "/c")),
        )
        assertEquals("/c", mergePathEntries(null, listOf("/c")))
        assertEquals("", mergePathEntries(null, emptyList()))
    }

    @Test
    fun `the PATH of the command appends the bun directory and the common directories`() {
        val path = pathWithCommonDirectories(mapOf("PATH" to "/custom", "HOME" to "/home/sc"))

        assertEquals(
            listOf(
                "/custom",
                "/home/sc/.bun/bin",
                "/usr/local/bin",
                "/opt/homebrew/bin",
                "/usr/bin",
                "/bin",
                "/usr/sbin",
                "/sbin",
                "/snap/bin",
            ).joinToString(File.pathSeparator),
            path,
        )
    }

    @Test
    fun `only an upper-case PATH and HOME are merged, as environment names are case-sensitive`() {
        val path = pathWithCommonDirectories(mapOf("Path" to "/other-variable", "home" to "/other-home"))
        val entries = path.split(File.pathSeparator)

        assertTrue("/other-variable" !in entries)
        assertTrue("/other-home/.bun/bin" !in entries)
    }

    @Test
    fun `a blank HOME falls back to the user home`() {
        val path = pathWithCommonDirectories(mapOf("HOME" to " "))

        assertTrue(path.startsWith("${System.getProperty("user.home")}/.bun/bin${File.pathSeparator}"))
    }
}
