package app.simplecloud.serverhost.shared.files

import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FileReplacementTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `replaces the target file`() {
        val source = directory.resolve("source.tmp")
        val target = directory.resolve("target.txt")
        source.writeText("new")
        target.writeText("old")

        replaceAtomically(source, target)

        assertEquals("new", target.readText())
        assertTrue(Files.notExists(source))
    }

    // A rename can't put a directory over a file. A plain move would first delete the file and then succeed, so it
    // must run only where an atomic move isn't supported, not after any failure.
    @Test
    fun `a failed atomic move is not retried as a plain move`() {
        val source = Files.createDirectory(directory.resolve("source"))
        val target = directory.resolve("target.txt")
        target.writeText("kept")

        assertFailsWith<IOException> { replaceAtomically(source, target) }

        assertEquals("kept", target.readText())
        assertTrue(source.isDirectory())
    }
}
