package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRules
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileMaterializer
import app.simplecloud.serverhost.runtime.secrets.files.materialize
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import app.simplecloud.serverhost.shared.archive.ArchiveType
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.*
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class FileBrowserArchivesTest {

    @TempDir
    lateinit var tempDir: Path

    private val secretAccess = SecretFileAccessCoordinator()

    @Test
    fun `compresses directory to zip archive`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("world/data"))
        root.resolve("world/server.properties").writeText("motd=SimpleCloud")
        root.resolve("world/data/version.txt").writeText("1")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val archive = service.compress(rootId, "world", "backups/world.zip", replace = false)

        assertEquals("backups/world.zip", archive.path)
        assertTrue(root.resolve("backups/world.zip").exists())
    }

    // `sc file compress --help` names the source "Remote file or directory".
    @Test
    fun `compresses a single file under its own name`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("world"))
        root.resolve("world/server.properties").writeText("motd=SimpleCloud")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        service.compress(service.rootId, "world/server.properties", "server.properties.zip", replace = false)

        val entries = listZipEntryNames(root.resolve("server.properties.zip"))
        assertEquals(listOf("server.properties"), entries)
    }

    @Test
    fun `does not write an archive over the file it compresses`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("notes.zip").writeText("not an archive yet")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val error = assertFailsWith<RestApiRequestException> {
            service.compress(service.rootId, "notes.zip", "notes.zip", replace = true)
        }

        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertEquals("not an archive yet", root.resolve("notes.zip").readText())
    }

    @Test
    fun `does not archive a secret-managed file`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory.resolve("plugins"))
        serverDirectory.resolve("plugins/credentials.yml").writeText("token={{ secrets.token }}\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "plaintext-token"))
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val managedFile = "running/persistent/lobby/plugins/credentials.yml"

        val error = assertFailsWith<RestApiRequestException> {
            service.compress(service.rootId, managedFile, "credentials.zip", replace = false)
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertFalse(root.resolve("credentials.zip").exists())
    }

    @Test
    fun `does not archive a directory containing secret-managed files`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        val pluginsDirectory = serverDirectory.resolve("plugins")
        Files.createDirectories(pluginsDirectory)
        pluginsDirectory.resolve("credentials.yml").writeText("token={{ secrets.token }}\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "plaintext-token"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.compress(
                rootId,
                "running/persistent/lobby/plugins",
                "plugins.zip",
                replace = false,
            )
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertFalse(root.resolve("plugins.zip").exists())
    }

    @Test
    fun `decompresses zip archive into directory`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(
            root.resolve("backup.zip"),
            "server.properties" to "motd=SimpleCloud",
            "plugins/readme.txt" to "hello",
        )

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val destination = service.decompress(rootId, "backup.zip", "restore", replace = false)

        assertEquals("restore", destination.path)
        assertEquals("motd=SimpleCloud", root.resolve("restore/server.properties").readText())
        assertEquals("hello", root.resolve("restore/plugins/readme.txt").readText())
    }

    @Test
    fun `does not decompress archive entries outside destination`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(root.resolve("bad.zip"), "../escaped.txt" to "nope")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "bad.zip", "restore", replace = false)
        }

        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertFalse(root.resolve("escaped.txt").exists())
    }

    @Test
    fun `does not decompress archive entries into internal directories`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val manifest = root.resolve("server/.simplecloud/secrets/manifest.yml")
        Files.createDirectories(manifest.parent)
        manifest.writeText("version: 1\nfiles: []\n")
        createZip(
            root.resolve("bad.zip"),
            ".simplecloud/secrets/manifest.yml" to "tampered",
        )

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "bad.zip", "server", replace = true)
        }

        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertEquals("version: 1\nfiles: []\n", manifest.readText())
    }

    @Test
    fun `extracts an archive by its content and warns when the name says another format`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("world"))
        root.resolve("world/server.properties").writeText("motd=SimpleCloud")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        service.compress(rootId, "world", "world.tar.gz", replace = false)
        Files.move(root.resolve("world.tar.gz"), root.resolve("world.zip"))

        startRecordingWarnings(ArchiveType::class.java).use { warnings ->
            service.decompress(rootId, "world.zip", "restore", replace = false)

            assertContains(warnings.messages.single(), "is a TAR_GZ archive, not what its name says")
        }
        assertEquals("motd=SimpleCloud", root.resolve("restore/server.properties").readText())
    }

    @Test
    fun `rejects corrupt archive as bad request`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("bad.zip").writeText("not a zip")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "bad.zip", "restore", replace = false)
        }
        assertEquals(HttpStatusCode.BadRequest, error.status)
    }

    @Test
    fun `does not compress directory containing ignored descendants`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("world/secret.txt")
        Files.createDirectories(root.resolve("world"))
        root.resolve("world/secret.txt").writeText("hidden")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.compress(rootId, "world", "world.zip", replace = false)
        }

        assertEquals(HttpStatusCode.Forbidden, error.status)
        assertFalse(root.resolve("world.zip").exists())
    }

    @Test
    fun `compresses and decompresses 7z and tar gz archives`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("world/data"))
        root.resolve("world/server.properties").writeText("motd=SimpleCloud")
        root.resolve("world/data/version.txt").writeText("1")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        for (archiveName in listOf("world.7z", "world.tar.gz")) {
            service.compress(rootId, "world", "backups/$archiveName", replace = false)
            val restore = "restore-${archiveName.substringAfter('.')}"
            service.decompress(rootId, "backups/$archiveName", restore, replace = false)

            assertEquals("motd=SimpleCloud", root.resolve("$restore/server.properties").readText())
            assertEquals("1", root.resolve("$restore/data/version.txt").readText())
        }
    }

    @Test
    fun `compress and decompress keep empty and nested empty directories in every archive format`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val world = root.resolve("world")
        Files.createDirectories(world.resolve("data"))
        Files.createDirectories(world.resolve("plugins/empty"))
        Files.createDirectories(world.resolve("plugins/nested/a/b"))
        Files.createDirectories(world.resolve("cache"))
        Files.createDirectories(world.resolve(LONG_DIRECTORY_PATH))
        world.resolve("server.properties").writeText("motd=SimpleCloud")
        world.resolve("data/version.txt").writeText("1")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        for (extension in ARCHIVE_EXTENSIONS) {
            service.compress(rootId, "world", "backups/world.$extension", replace = false)
            val restore = "restore-$extension"
            service.decompress(rootId, "backups/world.$extension", restore, replace = false)

            assertTrue(Files.isDirectory(root.resolve("$restore/plugins/empty")), extension)
            assertTrue(Files.isDirectory(root.resolve("$restore/plugins/nested/a/b")), extension)
            assertTrue(Files.isDirectory(root.resolve("$restore/cache")), extension)
            assertTrue(Files.isDirectory(root.resolve("$restore/$LONG_DIRECTORY_PATH")), extension)
            assertEquals(snapshotTree(world), snapshotTree(root.resolve(restore)), extension)
        }
    }

    @Test
    fun `compress and decompress round trip file contents unchanged in every archive format`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val world = root.resolve("world")
        Files.createDirectories(world.resolve("region/deep/nested"))
        world.resolve("server.properties").writeText("motd=SimpleCloud\nmax-players=20\n")
        Files.write(world.resolve("region/r.0.0.mca"), ByteArray(256) { it.toByte() })
        Files.write(world.resolve("region/deep/nested/large.bin"), ByteArray(200_000) { (it * 31 % 251).toByte() })
        Files.write(world.resolve("empty.txt"), ByteArray(0))
        Files.createDirectories(world.resolve(LONG_DIRECTORY_PATH))
        world.resolve("$LONG_DIRECTORY_PATH/long-file-name.txt").writeText("long")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        for (extension in ARCHIVE_EXTENSIONS) {
            service.compress(rootId, "world", "backups/world.$extension", replace = false)
            val restore = "restore-$extension"
            service.decompress(rootId, "backups/world.$extension", restore, replace = false)

            assertTrue(Files.isRegularFile(root.resolve("$restore/empty.txt")), extension)
            assertEquals(snapshotTree(world), snapshotTree(root.resolve(restore)), extension)
        }
    }

    @Test
    fun `compressed archives contain relative entries for files and empty directories only`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val world = root.resolve("world")
        Files.createDirectories(world.resolve("plugins/empty"))
        world.resolve("plugins/readme.txt").writeText("hello")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        service.compress(rootId, "world", "world.zip", replace = false)
        service.compress(rootId, "world", "world.tar", replace = false)
        service.compress(rootId, "world", "world.7z", replace = false)

        val zipEntryNames = listZipEntryNames(root.resolve("world.zip"))
        val tarEntries = TarArchiveInputStream(Files.newInputStream(root.resolve("world.tar"))).use { tar ->
            generateSequence { tar.nextEntry }.map { it.name to it.isDirectory }.toList()
        }
        val sevenZEntries = SevenZFile.builder().setPath(root.resolve("world.7z")).get().use { sevenZ ->
            sevenZ.entries.map { it.name to it.isDirectory }
        }

        val sevenZAttributes = SevenZFile.builder().setPath(root.resolve("world.7z")).get().use { sevenZ ->
            sevenZ.entries.map { it.name to (it.hasWindowsAttributes to it.windowsAttributes) }
        }

        val expected = listOf("plugins/empty/" to true, "plugins/readme.txt" to false)
        // A zip marks a directory by the `/` at the end of its name.
        val expectedZipNames = expected.map { (name, _) -> name }
        assertEquals(expectedZipNames.toSet(), zipEntryNames.toSet())
        assertEquals(expected.toSet(), tarEntries.toSet())
        val expectedSevenZ = expected.map { (name, directory) -> name.trimEnd('/') to directory }
        assertEquals(expectedSevenZ.toSet(), sevenZEntries.toSet())
        assertEquals(
            setOf("plugins/empty" to (true to 0x10), "plugins/readme.txt" to (true to 0x20)),
            sevenZAttributes.toSet(),
        )
    }

    @Test
    fun `does not compress directory containing symbolic links next to empty directories`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val outside = Files.createTempDirectory(tempDir, "file-browser-outside")
        Files.createDirectories(root.resolve("world/plugins/empty"))
        Files.createSymbolicLink(root.resolve("world/plugins/linked"), outside)

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        for (extension in ARCHIVE_EXTENSIONS) {
            val error = assertFailsWith<RestApiRequestException>(extension) {
                service.compress(rootId, "world", "world.$extension", replace = false)
            }
            assertEquals(HttpStatusCode.Forbidden, error.status, extension)
            assertFalse(root.resolve("world.$extension").exists(), extension)
        }
    }

    @Test
    fun `decompressing archives with directory entries keeps replace and conflict behaviour`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val world = root.resolve("world")
        Files.createDirectories(world.resolve("plugins/empty"))
        world.resolve("server.properties").writeText("motd=Archive")
        world.resolve("plugins/readme.txt").writeText("hello")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        for (extension in ARCHIVE_EXTENSIONS) {
            service.compress(rootId, "world", "backups/world.$extension", replace = false)
            val restore = root.resolve("restore-$extension")
            Files.createDirectories(restore.resolve("plugins/empty"))
            restore.resolve("plugins/empty/kept.txt").writeText("kept")
            restore.resolve("server.properties").writeText("motd=Existing")

            service.decompress(rootId, "backups/world.$extension", "restore-$extension", replace = false)
            assertEquals("motd=Existing", restore.resolve("server.properties").readText(), extension)
            assertEquals("hello", restore.resolve("plugins/readme.txt").readText(), extension)
            assertEquals("kept", restore.resolve("plugins/empty/kept.txt").readText(), extension)

            service.decompress(rootId, "backups/world.$extension", "restore-$extension", replace = true)
            assertEquals("motd=Archive", restore.resolve("server.properties").readText(), extension)
            assertEquals("kept", restore.resolve("plugins/empty/kept.txt").readText(), extension)

            val conflict = root.resolve("conflict-$extension")
            Files.createDirectories(conflict.resolve("server.properties"))
            val error = assertFailsWith<RestApiRequestException>(extension) {
                service.decompress(rootId, "backups/world.$extension", "conflict-$extension", replace = true)
            }
            assertEquals(HttpStatusCode.Conflict, error.status, extension)
            assertEquals("Archive entry conflicts with a directory", error.message, extension)
        }
    }

    @Test
    fun `decompressing an empty directory onto an existing file reports a conflict`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("world/cache"))

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        for (extension in ARCHIVE_EXTENSIONS) {
            service.compress(rootId, "world", "backups/world.$extension", replace = false)
            val restore = root.resolve("restore-$extension")
            Files.createDirectories(restore)
            restore.resolve("cache").writeText("existing")

            for (replace in listOf(false, true)) {
                val error = assertFailsWith<RestApiRequestException>(extension) {
                    service.decompress(rootId, "backups/world.$extension", "restore-$extension", replace)
                }
                assertEquals(HttpStatusCode.Conflict, error.status, extension)
                assertEquals("Archive entry conflicts with a file", error.message, extension)
                assertEquals("existing", restore.resolve("cache").readText(), extension)
            }
        }
    }

    @Test
    fun `decompressing a file below an existing file reports a conflict`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(root.resolve("backup.zip"), "plugins/readme.txt" to "hello")
        Files.createDirectories(root.resolve("restore"))
        root.resolve("restore/plugins").writeText("existing")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "backup.zip", "restore", replace = true)
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals("Archive entry conflicts with a file", error.message)
        assertEquals("existing", root.resolve("restore/plugins").readText())
    }

    @Test
    fun `decompressing below an existing file at any depth reports a conflict`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(root.resolve("nested-file.zip"), "plugins/config/readme.txt" to "hello")
        createZip(root.resolve("nested-directory.zip"), "plugins/config/" to "")
        createZip(root.resolve("self-conflict.zip"), "plugins" to "file", "plugins/config/readme.txt" to "hello")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val selfConflict = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "self-conflict.zip", "restore-self-conflict", replace = false)
        }
        assertEquals(HttpStatusCode.Conflict, selfConflict.status)
        assertEquals("Archive entry conflicts with a file", selfConflict.message)
        assertFalse(root.resolve("restore-self-conflict").exists())

        for (archive in listOf("nested-file.zip", "nested-directory.zip")) {
            val restore = root.resolve("restore-$archive")
            Files.createDirectories(restore)
            restore.resolve("plugins").writeText("existing")

            val error = assertFailsWith<RestApiRequestException>(archive) {
                service.decompress(rootId, archive, "restore-$archive", replace = false)
            }

            assertEquals(HttpStatusCode.Conflict, error.status, archive)
            assertEquals("Archive entry conflicts with a file", error.message, archive)
            assertEquals("existing", restore.resolve("plugins").readText(), archive)
        }
    }

    @Test
    fun `decompress errors name the path relative to the root instead of the server path`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(root.resolve("backup.zip"), "locked/readme.txt" to "hello")
        val locked = root.resolve("restore/locked")
        Files.createDirectories(locked)

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        assumeTrue(
            "posix" in locked.fileSystem.supportedFileAttributeViews(),
            "the file system has no POSIX permissions",
        )
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-x------"))
        try {
            assumeFalse(Files.isWritable(locked), "the user can write to read-only directories")

            val error = assertFailsWith<RestApiRequestException> {
                service.decompress(rootId, "backup.zip", "restore", replace = false)
            }

            assertEquals(HttpStatusCode.BadRequest, error.status)
            val message = assertNotNull(error.message)
            assertTrue(message.startsWith("Could not decompress archive: restore/locked/"), message)
            assertTrue(message.endsWith(": Permission denied"), message)
            assertFalse(message.contains(root.toString()), message)
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun `decompressing an encrypted archive does not show the server path`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        SevenZOutputFile(root.resolve("encrypted.7z").toFile(), "secret".toCharArray()).use { sevenZ ->
            val file = SevenZArchiveEntry()
            file.name = "readme.txt"
            sevenZ.putArchiveEntry(file)
            sevenZ.write("hello".toByteArray())
            sevenZ.closeArchiveEntry()
        }

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "encrypted.7z", "restore", replace = false)
        }

        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertEquals("Archive is encrypted", error.message)
    }

    @Test
    fun `decompress skips 7z anti items`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        SevenZOutputFile(root.resolve("update.7z").toFile()).use { sevenZ ->
            val antiItem = SevenZArchiveEntry()
            antiItem.name = "server.properties"
            antiItem.isAntiItem = true
            sevenZ.putArchiveEntry(antiItem)
            sevenZ.closeArchiveEntry()
            val file = SevenZArchiveEntry()
            file.name = "readme.txt"
            sevenZ.putArchiveEntry(file)
            sevenZ.write("hello".toByteArray())
            sevenZ.closeArchiveEntry()
        }
        Files.createDirectories(root.resolve("restore"))
        root.resolve("restore/server.properties").writeText("motd=Existing")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        service.decompress(rootId, "update.7z", "restore", replace = true)

        assertEquals("motd=Existing", root.resolve("restore/server.properties").readText())
        assertEquals("hello", root.resolve("restore/readme.txt").readText())
    }

    // A folder that isn't empty can't be moved across file systems, so the entries must be staged inside an existing
    // destination, which may be a mount point. A test can't mount one; where the staging happens shows in which
    // leftover of an earlier run is cleaned up, as staging cleans up only the folder it stages in.
    @Test
    fun `extracting into an existing folder stages inside it`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("restore"))
        val leftoverInDestination = root.resolve("restore/.extract-1.tmp")
        val leftoverNextToDestination = root.resolve(".extract-2.tmp")
        leftoverInDestination.writeText("left over")
        leftoverNextToDestination.writeText("left over")
        createZip(root.resolve("backup.zip"), "plugins/readme.txt" to "hello")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        service.decompress(service.rootId, "backup.zip", "restore", replace = false)

        assertEquals("hello", root.resolve("restore/plugins/readme.txt").readText())
        assertFalse(leftoverInDestination.exists())
        assertTrue(leftoverNextToDestination.exists())
    }

    @Test
    fun `decompress keeps existing files unless replace is requested`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("restore"))
        root.resolve("restore/server.properties").writeText("motd=Existing")
        createZip(
            root.resolve("backup.zip"),
            "server.properties" to "motd=Archive",
            "plugins/readme.txt" to "hello",
        )

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        service.decompress(rootId, "backup.zip", "restore", replace = false)
        assertEquals("motd=Existing", root.resolve("restore/server.properties").readText())
        assertEquals("hello", root.resolve("restore/plugins/readme.txt").readText())

        service.decompress(rootId, "backup.zip", "restore", replace = true)
        assertEquals("motd=Archive", root.resolve("restore/server.properties").readText())
    }

    @Test
    fun `does not decompress archive entries through symbolic links`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val outside = Files.createTempDirectory(tempDir, "file-browser-outside")
        Files.createDirectories(root.resolve("restore"))
        Files.createSymbolicLink(root.resolve("restore/plugins"), outside)
        createZip(root.resolve("backup.zip"), "plugins/readme.txt" to "hello")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "backup.zip", "restore", replace = true)
        }

        assertEquals(HttpStatusCode.Forbidden, error.status)
        assertFalse(outside.resolve("readme.txt").exists())
    }

    @Test
    fun `rejects archives with more entries than the entry limit`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(root.resolve("two.zip"), "a.txt" to "a", "b.txt" to "b")
        createZip(root.resolve("three.zip"), "a.txt" to "a", "b.txt" to "b", "c.txt" to "c")
        Files.createDirectories(root.resolve("world"))
        root.resolve("world/a.txt").writeText("a")
        root.resolve("world/b.txt").writeText("b")
        root.resolve("world/c.txt").writeText("c")
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id
        TestFileBrowser(tempDir, pathResolver, secretAccess)
            .compress(rootId, "world", "world.7z", replace = false)
        val service = TestFileBrowser(
            tempDir,
            pathResolver,
            secretAccess,
            limits = FileBrowserLimits.DEFAULT.copy(maxArchiveEntries = 2),
        )

        service.decompress(rootId, "two.zip", "two", replace = false)
        val zipError = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "three.zip", "three", replace = false)
        }
        val sevenZError = assertFailsWith<RestApiRequestException> {
            service.decompress(rootId, "world.7z", "world-restore", replace = false)
        }

        assertEquals("b", root.resolve("two/b.txt").readText())
        for (error in listOf(zipError, sevenZError)) {
            assertEquals(HttpStatusCode.PayloadTooLarge, error.status)
            assertEquals("Archive contains too many entries", error.message)
        }
        assertFalse(root.resolve("three").exists())
        assertFalse(root.resolve("world-restore").exists())
    }

    // Detecting the format reads the start of the decompressed tar, which makes the xz decoder allocate its dictionary.
    @Test
    fun `refuses an xz archive whose dictionary needs more than the memory limit without allocating it`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        writeXzAskingForHugeDictionary(root.resolve("huge-dictionary.tar.xz"))
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(service.rootId, "huge-dictionary.tar.xz", "restore", replace = false)
        }

        assertEquals(HttpStatusCode.PayloadTooLarge, error.status)
        assertEquals("Archive requires too much memory to decompress", error.message)
        assertFalse(root.resolve("restore").exists())
    }

    @Test
    fun `rejects archives that extract to more bytes than the extract limit`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(root.resolve("fits.zip"), "a.txt" to "a".repeat(10), "b.txt" to "b".repeat(10))
        createZip(root.resolve("large-entry.zip"), "large.txt" to "x".repeat(25))
        createZip(root.resolve("large-total.zip"), "a.txt" to "a".repeat(15), "b.txt" to "b".repeat(15))
        Files.createDirectories(root.resolve("world"))
        root.resolve("world/large.txt").writeText("x".repeat(25))
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id
        val unlimited = TestFileBrowser(tempDir, pathResolver, secretAccess)
        unlimited.compress(rootId, "world", "world.7z", replace = false)
        unlimited.compress(rootId, "world", "world.tar.gz", replace = false)
        val service = TestFileBrowser(
            tempDir,
            pathResolver,
            secretAccess,
            limits = FileBrowserLimits.DEFAULT.copy(maxArchiveExtractBytes = 20),
        )

        service.decompress(rootId, "fits.zip", "fits", replace = false)
        val errors = listOf("large-entry.zip", "large-total.zip", "world.7z", "world.tar.gz").map { archive ->
            assertFailsWith<RestApiRequestException> {
                service.decompress(rootId, archive, "restore-$archive", replace = false)
            }
        }

        assertEquals("b".repeat(10), root.resolve("fits/b.txt").readText())
        for (error in errors) {
            assertEquals(HttpStatusCode.PayloadTooLarge, error.status)
            assertEquals("Archive is too large to extract", error.message)
        }
        assertFalse(root.resolve("restore-large-entry.zip").exists())
        assertFalse(root.resolve("restore-large-total.zip").exists())
    }

    @Test
    fun `an archive refused part-way leaves the destination as it was`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        createZip(root.resolve("three.zip"), "a.txt" to "new a", "b.txt" to "new b", "c.txt" to "new c")
        val restore = Files.createDirectories(root.resolve("restore"))
        restore.resolve("a.txt").writeText("old a")
        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            secretAccess,
            limits = FileBrowserLimits.DEFAULT.copy(maxArchiveEntries = 2),
        )
        val before = snapshotTree(restore)

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(service.rootId, "three.zip", "restore", replace = true)
        }

        assertEquals(HttpStatusCode.PayloadTooLarge, error.status)
        assertEquals(before, snapshotTree(restore))
        assertEquals(listOf("restore", "three.zip"), listFiles(root).map { path -> path.fileName.toString() })
    }

    @Test
    fun `does not extract into an ignored file or directory`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("secret.txt\nlogs/\n")
        createZip(root.resolve("file.zip"), "secret.txt" to "from archive")
        createZip(root.resolve("directory.zip"), "logs/" to "")
        createZip(root.resolve("below-directory.zip"), "logs/latest.log" to "from archive")
        val restore = Files.createDirectories(root.resolve("restore"))
        restore.resolve("secret.txt").writeText("kept")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        for (archive in listOf("file.zip", "directory.zip", "below-directory.zip")) {
            for (replace in listOf(false, true)) {
                val error = assertFailsWith<RestApiRequestException>("$archive replace=$replace") {
                    service.decompress(service.rootId, archive, "restore", replace)
                }
                assertEquals(HttpStatusCode.Forbidden, error.status, "$archive replace=$replace")
            }
        }

        assertEquals("kept", restore.resolve("secret.txt").readText())
        assertFalse(restore.resolve("logs").exists())
    }

    @Test
    fun `does not replace a secret-managed file when extracting`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = Files.createDirectories(root.resolve("running/persistent/lobby"))
        val credentials = serverDirectory.resolve("credentials.yml")
        credentials.writeText("token={{ secrets.token }}\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "plaintext-token"))
        createZip(root.resolve("backup.zip"), "credentials.yml" to "token=replaced\n")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val error = assertFailsWith<RestApiRequestException> {
            service.decompress(service.rootId, "backup.zip", "running/persistent/lobby", replace = true)
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals("token=plaintext-token\n", credentials.readText())
    }

    @Test
    fun `does not archive a server directory or the running directory with materialized secrets`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = Files.createDirectories(root.resolve("running/persistent/lobby"))
        serverDirectory.resolve("credentials.yml").writeText("token={{ secrets.token }}\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "plaintext-token"))
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        for (source in listOf("running/persistent/lobby", "running")) {
            val error = assertFailsWith<RestApiRequestException>(source) {
                service.compress(service.rootId, source, "export.zip", replace = false)
            }
            assertEquals(HttpStatusCode.Forbidden, error.status, source)
            assertFalse(root.resolve("export.zip").exists(), source)
        }
    }

    private fun listFiles(directory: Path): List<Path> {
        return Files.list(directory).use { stream ->
            stream.sorted().toList()
        }
    }

    private fun snapshotTree(directory: Path): Map<String, List<Byte>?> {
        return Files.walk(directory).use { paths ->
            paths.filter { it != directory }.toList().associate { path ->
                val content = when {
                    Files.isDirectory(path) -> null
                    else -> Files.readAllBytes(path).toList()
                }
                directory.relativize(path).toString() to content
            }
        }
    }

    // A small xz stream whose block header asks for a 1.5 GiB dictionary, the largest the xz library accepts. The
    // header's CRC32 is recomputed, so only the dictionary size makes a decoder refuse it.
    private fun writeXzAskingForHugeDictionary(file: Path) {
        val compressed = ByteArrayOutputStream()
        XZOutputStream(compressed, LZMA2Options(0)).use { xz -> xz.write(ByteArray(TAR_BLOCK_SIZE)) }
        val bytes = compressed.toByteArray()
        val blockHeaderStart = XZ_STREAM_HEADER_SIZE
        val blockHeaderSize = (bytes[blockHeaderStart] + 1) * 4
        val crcStart = blockHeaderStart + blockHeaderSize - 4
        // Size byte, flags, LZMA2 filter ID, properties size, then the properties byte: the dictionary size.
        bytes[blockHeaderStart + 4] = LZMA2_LARGEST_DICTIONARY
        val crc = CRC32()
        crc.update(bytes, blockHeaderStart, crcStart - blockHeaderStart)
        val crcBuffer = ByteBuffer.allocate(4)
        crcBuffer.order(ByteOrder.LITTLE_ENDIAN)
        crcBuffer.putInt(crc.value.toInt())
        val crcBytes = crcBuffer.array()
        crcBytes.copyInto(bytes, crcStart)
        Files.write(file, bytes)
    }

    private fun createZip(path: Path, vararg entries: Pair<String, String>) {
        ZipOutputStream(Files.newOutputStream(path)).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }

    private companion object {
        val ARCHIVE_EXTENSIONS = listOf("zip", "tar", "tar.gz", "tgz", "tar.bz2", "tbz2", "tar.xz", "txz", "7z")
        val LONG_DIRECTORY_PATH = "d".repeat(60) + "/" + "e".repeat(60)
        const val TAR_BLOCK_SIZE = 512
        const val XZ_STREAM_HEADER_SIZE = 12

        // 3 << 29 bytes; the decoder needs about 1.5 GiB for it.
        const val LZMA2_LARGEST_DICTIONARY: Byte = 37
    }
}
