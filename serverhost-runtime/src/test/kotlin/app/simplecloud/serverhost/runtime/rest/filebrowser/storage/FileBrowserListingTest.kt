package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRules
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntryType
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.writeText
import kotlin.test.*

class FileBrowserListingTest {

    @TempDir
    lateinit var tempDir: Path

    private val secretAccess = SecretFileAccessCoordinator()

    @Test
    fun `variable roots support listing before first upload and preserve the configured cache path`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-variables")
        val cache = root.resolve("different-cache")
        val resolver = FileBrowserPathResolver(listOf(root), pathVariables = mapOf("cache-dir" to cache))
        val service = TestFileBrowser(tempDir, resolver, secretAccess)
        val target = resolver.resolve("{{ cache-dir }}", "servers/custom").permissionTarget

        assertEquals(resolver.installRootId, target.root)
        assertEquals("different-cache/servers/custom", target.path)
        assertTrue(service.listTree(target.root, target.path).entries.isEmpty())
        assertFalse(cache.exists())
        service.write("{{ cache-dir }}", "servers/custom/server.jar", ByteReadChannel(byteArrayOf(1, 2, 3)))
        assertTrue(cache.resolve("servers/custom/server.jar").exists())
        assertEquals(listOf("server.jar"), service.list(target.root, target.path).entries.map { it.name })
    }

    // The dashboard lists its custom jars through `{{ cache-dir }}` and checks each entry's path against the answer's.
    @Test
    fun `listing through a variable root answers with the configured root and its relative path`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-variables")
        val cache = root.resolve("different-cache")
        Files.createDirectories(cache.resolve("servers/custom"))
        cache.resolve("servers/custom/server.jar").writeText("jar")
        val resolver = FileBrowserPathResolver(listOf(root), pathVariables = mapOf("cache-dir" to cache))
        val service = TestFileBrowser(tempDir, resolver, secretAccess)

        val listed = service.list("{{ cache-dir }}", "servers/custom")
        val tree = service.listTree("{{ cache-dir }}", "servers/custom")

        for (answer in listOf(listed, tree)) {
            assertEquals(resolver.installRootId, answer.root)
            assertEquals("different-cache/servers/custom", answer.path)
            assertEquals(listOf("different-cache/servers/custom/server.jar"), answer.entries.map { it.path })
        }
    }

    @Test
    fun `does not expose the internal simplecloud directory`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve(".simplecloud/secrets"))
        root.resolve(".simplecloud/secrets/manifest.yml").writeText("version: 1\nfiles: []\n")
        root.resolve("server.properties").writeText("motd=SimpleCloud")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val listed = service.list(rootId, null)

        assertEquals(listOf("server.properties"), listed.entries.map { it.path })
        val error = assertFailsWith<RestApiRequestException> {
            service.write(rootId, ".simplecloud/secrets/manifest.yml", ByteReadChannel("tampered"))
        }

        assertEquals(HttpStatusCode.Forbidden, error.status)
    }

    @Test
    fun `lists a bounded directory depth`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("plugins/config/messages"))
        Files.createDirectories(root.resolve("world/region"))
        root.resolve("plugins/a.jar").writeText("a")
        root.resolve("plugins/config/settings.yml").writeText("settings")
        root.resolve("plugins/config/messages/en.yml").writeText("messages")
        root.resolve("server.properties").writeText("motd=SimpleCloud")
        root.resolve("world/region/r.0.0.mca").writeText("region")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val response = service.list(rootId, null, depth = 2)

        assertEquals(2, response.depth)
        assertEquals(
            setOf(
                "plugins",
                "plugins/a.jar",
                "plugins/config",
                "server.properties",
                "world",
                "world/region",
            ),
            response.entries.map { it.path }.toSet(),
        )
    }

    @Test
    fun `rejects file list depth outside supported range`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.list(rootId, null, depth = 6)
        }
        assertEquals(HttpStatusCode.BadRequest, error.status)
    }

    @Test
    fun `paginates tree listing with a stable cursor`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("plugins"))
        Files.createDirectories(root.resolve("world/region"))
        root.resolve("plugins/a.jar").writeText("a")
        root.resolve("plugins/b.jar").writeText("b")
        root.resolve("server.properties").writeText("motd=SimpleCloud")
        root.resolve("world/region/r.0.0.mca").writeText("region")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val entries = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = service.listTree(rootId, null, limit = 2, cursor = cursor)
            entries += page.entries.map { it.path }
            pages += 1
            cursor = page.nextCursor
            if (page.hasMore) {
                assertNotNull(cursor)
            }
        } while (cursor != null)

        assertTrue(pages > 1)
        assertEquals(entries.toSet().size, entries.size)
        assertEquals(
            setOf(
                "plugins",
                "plugins/a.jar",
                "plugins/b.jar",
                "server.properties",
                "world",
                "world/region",
                "world/region/r.0.0.mca",
            ),
            entries.toSet(),
        )
    }

    @Test
    fun `a new tree walk sees a file change that leaves its directory unchanged`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("plugins"))
        val config = root.resolve("plugins/config.yml")
        config.writeText("a")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val directoryModifiedBefore = Files.getLastModifiedTime(root.resolve("plugins"))

        val first = service.listTree(service.rootId, null, limit = 100)
        config.writeText("abc")
        val second = service.listTree(service.rootId, null, limit = 100)

        assertEquals(directoryModifiedBefore, Files.getLastModifiedTime(root.resolve("plugins")))
        assertEquals(1L, first.entries.single { it.path == "plugins/config.yml" }.size)
        assertEquals(3L, second.entries.single { it.path == "plugins/config.yml" }.size)
    }

    @Test
    fun `a paged tree walk keeps its snapshot while files change, until its last page`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("b.txt").writeText("b")
        root.resolve("c.txt").writeText("c")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val first = service.listTree(service.rootId, null, limit = 1)
        service.write(service.rootId, "a.txt", ByteReadChannel("a"))
        val second = service.listTree(
            service.rootId,
            null,
            limit = 1,
            cursor = first.nextCursor,
            snapshotId = first.snapshotId,
        )

        val afterTheLastPage = assertFailsWith<RestApiRequestException> {
            service.listTree(service.rootId, null, limit = 1, snapshotId = first.snapshotId)
        }

        assertEquals(listOf("b.txt"), first.entries.map { it.path })
        assertEquals(listOf("c.txt"), second.entries.map { it.path })
        assertEquals(2, second.totalEntries)
        assertFalse(second.hasMore)
        assertEquals("Tree snapshot expired", afterTheLastPage.message)
    }

    @Test
    fun `lists a directory it may not read without its contents`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val locked = Files.createDirectories(root.resolve("locked"))
        locked.resolve("hidden.txt").writeText("hidden")
        root.resolve("open.txt").writeText("open")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        assumeTrue(
            "posix" in locked.fileSystem.supportedFileAttributeViews(),
            "the file system has no POSIX permissions",
        )
        Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("---------"))
        try {
            assumeFalse(Files.isReadable(locked), "the user can read unreadable directories")

            val tree = service.listTree(service.rootId, null)
            val listed = service.list(service.rootId, null, depth = 2)

            assertEquals(listOf("locked", "open.txt"), tree.entries.map { it.path })
            assertEquals(listOf("locked", "open.txt"), listed.entries.map { it.path })
        } finally {
            Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun `rejects stale tree cursor`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("server.properties").writeText("motd=SimpleCloud")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.listTree(rootId, null, limit = 2, cursor = "missing.txt")
        }

        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertTrue(error.message.orEmpty().contains("cursor", ignoreCase = true))
    }

    // A page can end on a name with a backslash or with spaces at its ends; the next page must start right after it.
    @Test
    fun `a tree page that ends on a name with a backslash or edge spaces continues from its cursor`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val names = listOf(" leading.txt", "back\\slash.txt", "trailing.txt ")
        for (name in names) {
            root.resolve(name).writeText(name)
        }
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val first = service.listTree(service.rootId, null, limit = 1)
        val second = service.listTree(service.rootId, null, 1, first.nextCursor, first.snapshotId)
        val third = service.listTree(service.rootId, null, 1, second.nextCursor, second.snapshotId)
        val pages = listOf(first, second, third)

        assertEquals(names, pages.map { page -> page.entries.single().path })
        assertEquals(listOf(" leading.txt", "back\\slash.txt", null), pages.map { page -> page.nextCursor })
    }

    @Test
    fun `tree listing compares cursors exactly and rejects snapshots of other paths`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("plugins"))
        Files.createDirectories(root.resolve("world"))
        root.resolve("plugins/a.jar").writeText("a")
        root.resolve("plugins/b.jar").writeText("b")
        root.resolve("world/level.dat").writeText("level")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val first = service.listTree(rootId, null, limit = 2, cursor = "")
        val second = service.listTree(rootId, null, limit = 2, cursor = "plugins/a.jar")
        val unlistedCursor = assertFailsWith<RestApiRequestException> {
            service.listTree(rootId, null, limit = 2, cursor = " /plugins\\a.jar/ ")
        }
        val error = assertFailsWith<RestApiRequestException> {
            service.listTree(rootId, "plugins", limit = 2, snapshotId = " ${assertNotNull(first.snapshotId)} ")
        }

        assertEquals(listOf("plugins", "world"), first.entries.map { it.path })
        assertEquals("world", first.nextCursor)
        assertEquals(listOf("plugins/b.jar", "world/level.dat"), second.entries.map { it.path })
        assertFalse(second.hasMore)
        assertNull(second.nextCursor)
        assertEquals("Tree cursor is no longer valid", unlistedCursor.message)
        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertTrue(error.message.orEmpty().contains("does not match"))
    }

    @Test
    fun `depth limited listing reports directories at the limit and skips ignored paths`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("logs/\n")
        Files.createDirectories(root.resolve("plugins/config"))
        Files.createDirectories(root.resolve("logs"))
        root.resolve("logs/latest.log").writeText("log")
        root.resolve("plugins/a.jar").writeText("abc")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val entries = service.list(rootId, null, depth = 2).entries

        assertEquals(listOf("plugins", "plugins/config", "plugins/a.jar"), entries.map { it.path })
        assertEquals(
            listOf(FileBrowserEntryType.DIRECTORY, FileBrowserEntryType.DIRECTORY, FileBrowserEntryType.FILE),
            entries.map { it.type },
        )
        assertEquals(listOf(null, null, 3L), entries.map { it.size })
    }
}
