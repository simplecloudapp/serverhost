package app.simplecloud.serverhost.runtime.launcher

import org.junit.jupiter.api.io.TempDir
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.io.path.exists
import kotlin.io.path.outputStream
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ResourceExtractorTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `copies every file of the bundled directory when the target directory does not exist`() {
        val target = directory.resolve("extracted")

        ResourceExtractor.extractResourceDirectoryIfMissing(RESOURCE_DIRECTORY, target)

        assertEquals("bundled a\n", target.resolve("a.txt").readText())
        assertEquals("bundled b\n", target.resolve("nested/b.txt").readText())
    }

    @Test
    fun `leaves an existing target directory as it is, even with bundled files missing from it`() {
        val target = Files.createDirectories(directory.resolve("extracted"))
        target.resolve("a.txt").writeText("changed by the user\n")

        ResourceExtractor.extractResourceDirectoryIfMissing(RESOURCE_DIRECTORY, target)

        assertEquals("changed by the user\n", target.resolve("a.txt").readText())
        assertFalse(target.resolve("nested/b.txt").exists())
    }

    @Test
    fun `copies every file of a directory bundled in a jar`() {
        val jar = directory.resolve("bundle.jar")
        writeJar(jar, mapOf("bundled/a.txt" to "jar a\n", "bundled/nested/b.txt" to "jar b\n", "other.txt" to "x"))
        val target = directory.resolve("extracted")

        URLClassLoader(arrayOf(jar.toUri().toURL()), null).use { jarClassLoader ->
            ResourceExtractor.extractResourceDirectoryIfMissing("bundled", target, jarClassLoader)
        }

        assertEquals("jar a\n", target.resolve("a.txt").readText())
        assertEquals("jar b\n", target.resolve("nested/b.txt").readText())
        assertFalse(target.resolve("other.txt").exists())
    }

    // The class loader finds the resource directory by its directory entry, which the build's jars have too.
    private fun writeJar(jar: Path, files: Map<String, String>) {
        JarOutputStream(jar.outputStream()).use { output ->
            output.putNextEntry(JarEntry("bundled/"))
            output.closeEntry()
            output.putNextEntry(JarEntry("bundled/nested/"))
            output.closeEntry()
            for ((name, text) in files) {
                output.putNextEntry(JarEntry(name))
                output.write(text.toByteArray())
                output.closeEntry()
            }
        }
    }

    private companion object {
        const val RESOURCE_DIRECTORY = "resource-extractor"
    }
}
