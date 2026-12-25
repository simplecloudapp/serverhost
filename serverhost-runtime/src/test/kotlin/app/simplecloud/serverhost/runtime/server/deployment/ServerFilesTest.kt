package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.FileSystems
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerFilesTest {

    private val tempDir = Files.createTempDirectory("ServerFilesTest")
    private val cache = Files.createTempDirectory(tempDir, "server-files-cache")
    private val serverDirectory = Files.createTempDirectory(tempDir, "server-files-server")

    @AfterTest
    fun deleteTempDir() {
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `a jar is hard-linked under its cache file name`() {
        val jar = Files.writeString(cache.resolve("PAPER-1.21.jar"), "jar")

        assertEquals("PAPER-1.21.jar", place(CachedServerFile.Jar(jar, JAVA_VERSION)))

        assertTrue(Files.isSameFile(jar, serverDirectory.resolve("PAPER-1.21.jar")))
        assertEquals(2, Files.getAttribute(jar, "unix:nlink"))
    }

    // Linking from another file system fails with an unchecked exception, not an IOException.
    @Test
    fun `a jar that can't be linked is copied`() {
        FileSystems.newFileSystem(cache.resolve("jars.zip"), mapOf("create" to "true")).use { zip ->
            val jar = Files.writeString(zip.getPath("/PAPER.jar"), "jar")

            assertEquals("PAPER.jar", place(CachedServerFile.Jar(jar, JAVA_VERSION)))
        }

        assertEquals("jar", Files.readString(serverDirectory.resolve("PAPER.jar")))
    }

    @Test
    fun `a jar that already is the server directory's file stays as it is`() {
        val jar = Files.writeString(serverDirectory.resolve("paper.jar"), "jar")

        assertNull(place(CachedServerFile.Jar(jar, JAVA_VERSION)))

        assertEquals("jar", Files.readString(jar))
    }

    @Test
    fun `another file with the jar's name is replaced by the link with a warning`() {
        val jar = Files.writeString(cache.resolve("PAPER.jar"), "new")
        val ownFile = Files.writeString(serverDirectory.resolve("PAPER.jar"), "old")

        val fileName = startRecordingWarnings(ServerFiles::class.java).use { warnings ->
            val placedFileName = place(CachedServerFile.Jar(jar, JAVA_VERSION))
            assertTrue(warnings.messages.single().contains(ownFile.toString()))
            placedFileName
        }

        assertEquals("PAPER.jar", fileName)
        assertTrue(Files.isSameFile(jar, ownFile))
        assertEquals("new", Files.readString(jar))
    }

    @Test
    fun `another file named server-binary is replaced with a warning`() {
        val binary = Files.writeString(cache.resolve("pumpkin"), "new")
        val ownFile = Files.writeString(serverDirectory.resolve("server-binary"), "old")

        val fileName = startRecordingWarnings(ServerFiles::class.java).use { warnings ->
            val placedFileName = place(CachedServerFile.Binary(binary))
            assertTrue(warnings.messages.single().contains(ownFile.toString()))
            placedFileName
        }

        assertEquals("server-binary", fileName)
        assertEquals("new", Files.readString(ownFile))
    }

    // A link that an earlier start couldn't record must still be removed after this start.
    @Test
    fun `a link to the jar left by an earlier start counts as placed, without a warning`() {
        val jar = Files.writeString(cache.resolve("PAPER.jar"), "jar")
        val leftoverLink = Files.createLink(serverDirectory.resolve("PAPER.jar"), jar)

        val fileName = startRecordingWarnings(ServerFiles::class.java).use { warnings ->
            val placedFileName = place(CachedServerFile.Jar(jar, JAVA_VERSION))
            assertEquals(emptyList(), warnings.messages)
            placedFileName
        }

        assertEquals("PAPER.jar", fileName)
        assertTrue(Files.isSameFile(jar, leftoverLink))
    }

    // The copy-to-template workflow copies placed files into the template, which the next start copies back.
    @Test
    fun `a copy of the jar is replaced by the link without a warning`() {
        val jar = Files.writeString(cache.resolve("PAPER.jar"), "jar")
        val copy = Files.writeString(serverDirectory.resolve("PAPER.jar"), "jar")

        startRecordingWarnings(ServerFiles::class.java).use { warnings ->
            place(CachedServerFile.Jar(jar, JAVA_VERSION))
            assertEquals(emptyList(), warnings.messages)
        }

        assertTrue(Files.isSameFile(jar, copy))
    }

    // An empty folder fails to be read, as a file without read permission does.
    @Test
    fun `a target that can't be read is replaced with a warning`() {
        val jar = Files.writeString(cache.resolve("PAPER.jar"), "jar")
        val unreadable = Files.createDirectory(serverDirectory.resolve("PAPER.jar"))

        startRecordingWarnings(ServerFiles::class.java).use { warnings ->
            place(CachedServerFile.Jar(jar, JAVA_VERSION))
            assertTrue(warnings.messages.single().contains(unreadable.toString()))
        }

        assertTrue(Files.isSameFile(jar, unreadable))
    }

    // Workflows write into existing extensionless files in place, which would change the cache through a link.
    @Test
    fun `java server files without a jar extension and binaries are copied, not linked`() {
        val extensionless = Files.writeString(cache.resolve("PAPER"), "jar")
        val binary = Files.writeString(cache.resolve("pumpkin"), "binary")

        assertEquals("PAPER", place(CachedServerFile.Jar(extensionless, JAVA_VERSION)))
        assertEquals("server-binary", place(CachedServerFile.Binary(binary)))

        assertFalse(Files.isSameFile(extensionless, serverDirectory.resolve("PAPER")))
        assertFalse(Files.isSameFile(binary, serverDirectory.resolve("server-binary")))
        assertEquals("binary", Files.readString(serverDirectory.resolve("server-binary")))
        assertTrue(Files.isExecutable(serverDirectory.resolve("server-binary")))
    }

    @Test
    fun `a binary's libraries are copied beside it under their own names`() {
        val binary = Files.writeString(cache.resolve("calcite"), "binary")
        val library = Files.writeString(cache.resolve("libwasmtime.so"), "library")
        val ownFile = Files.writeString(serverDirectory.resolve("libwasmtime.so"), "old")
        val serverFile = CachedServerFile.Binary(binary, listOf(library))

        startRecordingWarnings(ServerFiles::class.java).use { warnings ->
            assertEquals("server-binary", place(serverFile))
            assertTrue(warnings.messages.single().contains(ownFile.toString()))
        }

        assertEquals(setOf("libwasmtime.so"), serverFile.libraries.keys)
        assertEquals("library", Files.readString(ownFile))
        assertFalse(Files.isSameFile(library, ownFile))
    }

    @Test
    fun `a binary that already is server-binary stays as it is`() {
        val binary = Files.writeString(serverDirectory.resolve("server-binary"), "binary")

        assertNull(place(CachedServerFile.Binary(binary)))
    }

    @Test
    fun `deletePlacedFiles deletes only the given files`() {
        listOf("PAPER.jar", "start-wrapper", "server.properties").forEach { name ->
            Files.writeString(serverDirectory.resolve(name), name)
        }

        ServerFiles.deletePlacedFiles(serverDirectory, listOf("PAPER.jar", "start-wrapper", "missing"))

        assertEquals(listOf(serverDirectory.resolve("server.properties")), serverDirectory.listDirectoryEntries())
    }

    @Test
    fun `deletePlacedFiles deletes the folders it leaves empty and keeps the others`() {
        val ownFolder = Files.createDirectories(serverDirectory.resolve("libraries/own"))
        val placedFolder = Files.createDirectories(serverDirectory.resolve("libraries/net/neoforge"))
        Files.writeString(placedFolder.resolve("neoforge.jar"), "jar")

        ServerFiles.deletePlacedFiles(serverDirectory, listOf("libraries/net/neoforge/neoforge.jar"))

        assertEquals(listOf(ownFolder), serverDirectory.resolve("libraries").listDirectoryEntries())
    }

    @Test
    fun `removing a linked jar keeps the cached jar`() {
        val jar = Files.writeString(cache.resolve("PAPER.jar"), "jar")
        val placed = listOfNotNull(place(CachedServerFile.Jar(jar, JAVA_VERSION)))

        ServerFiles.deletePlacedFiles(serverDirectory, placed)

        assertFalse(serverDirectory.resolve("PAPER.jar").exists())
        assertEquals("jar", Files.readString(jar))
    }

    @Test
    fun `placed files are kept in the cache entry`() {
        val entry = BasicConfigurationNode.root()

        assertEquals(emptyList(), entry.readPlacedFiles())
        entry.writePlacedFiles(listOf("PAPER.jar", "start-wrapper"))

        assertEquals(listOf("PAPER.jar", "start-wrapper"), entry.readPlacedFiles())
        assertEquals(listOf("PAPER.jar", "start-wrapper"), entry.node("placed-files").getList(String::class.java))
    }

    // As ServerDeployment.launch places it; returns the placed file's name, `null` if nothing was placed.
    private fun place(serverFile: CachedServerFile): String? {
        val fileName = ServerFiles.nameToPlaceUnlessAlreadyThere(serverFile, serverDirectory)
        if (fileName != null) {
            ServerFiles.placeServerFile(serverFile, serverDirectory)
        }
        ServerFiles.placeLibraries(serverFile, serverDirectory)
        return fileName
    }

    private companion object {
        const val JAVA_VERSION = "21"
    }
}
