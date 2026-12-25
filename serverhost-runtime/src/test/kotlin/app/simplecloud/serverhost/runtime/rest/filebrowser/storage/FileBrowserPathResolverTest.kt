package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRules
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.writeText
import kotlin.test.*

class FileBrowserPathResolverTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `variable roots resolve against configured cache and return real permission targets`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-variable")
        val cache = root.resolve("other-cache")
        val resolver = FileBrowserPathResolver(listOf(root), pathVariables = mapOf("cache-dir" to cache))
        val target = resolver.resolve("{{ cache-dir }}", "servers/custom/test.jar").permissionTarget
        assertEquals(resolver.installRootId, target.root)
        assertEquals("other-cache/servers/custom/test.jar", target.path)
        assertEquals(
            cache.resolve("servers/custom/test.jar"),
            resolver.resolve("{{cache-dir}}", "servers/custom/test.jar").absolute,
        )
        assertFalse(Files.exists(cache))
    }

    @Test
    fun `variable roots cannot escape configured roots or bypass ignored paths`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-variable-security")
        val outside = Files.createTempDirectory(tempDir, "file-browser-variable-outside")
        val resolver = FileBrowserPathResolver(
            listOf(root),
            pathVariables = mapOf(
                "cache-dir" to root.resolve("cache"),
                "outside" to outside,
            ),
        )
        assertRefused(HttpStatusCode.Forbidden) { resolver.resolve("{{ outside }}", "server.jar") }
        assertRefused(HttpStatusCode.NotFound) { resolver.resolve("{{ missing }}", "server.jar") }
        assertRefused(HttpStatusCode.Forbidden) { resolver.resolve("{{ cache-dir }}", "../server.jar") }
        assertRefused(HttpStatusCode.Forbidden) {
            resolver.resolve("{{ cache-dir }}", ".simplecloud/secret")
        }
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("cache/servers/custom/")
        assertRefused(HttpStatusCode.Forbidden) {
            resolver.resolve("{{ cache-dir }}", "servers/custom", expectedDirectory = true)
        }
    }

    @Test
    fun `variable roots cannot bypass symlinks and can use explicitly configured external caches`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-variable-link")
        val outside = Files.createTempDirectory(tempDir, "file-browser-variable-cache")
        Files.createSymbolicLink(root.resolve("cache"), outside)
        val linked = FileBrowserPathResolver(listOf(root), pathVariables = mapOf("cache-dir" to root.resolve("cache")))
        assertRefused(HttpStatusCode.Forbidden) { linked.resolve("{{ cache-dir }}", "server.jar") }
        val external = FileBrowserPathResolver(listOf(root, outside), pathVariables = mapOf("cache-dir" to outside))
        assertEquals(outside.resolve("server.jar"), external.resolve("{{ cache-dir }}", "server.jar").absolute)
        assertEquals("server.jar", external.resolve("{{ cache-dir }}", "server.jar").permissionTarget.path)
    }

    @Test
    fun `rejects paths listed in file browser ignore file`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText(
            """
            secrets/
            *.key
            nested/private.txt
            """.trimIndent(),
        )
        root.resolve("secrets").createDirectories()
        root.resolve("secrets/token.txt").createFile()
        root.resolve("public.txt").createFile()

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "secrets/token.txt")
        }
        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "server.key")
        }
        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "nested/private.txt")
        }
        assertEquals(root.resolve("public.txt").normalize(), pathResolver.resolve(rootId, "public.txt").absolute)
    }

    @Test
    fun `protects ignore file itself`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("secret.txt")

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, FileBrowserIgnoreRules.FILE_NAME)
        }
    }

    @Test
    fun `rejects reserved ignore file paths even when they do not exist yet`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, FileBrowserIgnoreRules.FILE_NAME)
        }
        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "plugins/${FileBrowserIgnoreRules.FILE_NAME}")
        }
        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "plugins/${FileBrowserIgnoreRules.FILE_NAME}/child")
        }
    }

    @Test
    fun `rejects parent directory traversal outside root`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "../outside.txt")
        }
    }

    @Test
    fun `resolves dots and outer slashes from the text alone`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        val path = pathResolver.locate(rootId, "/plugins/./config.yml/")

        assertEquals(root.resolve("plugins/config.yml"), path.absolute)
        assertEquals("plugins/config.yml", path.permissionTarget.path)
    }

    @Test
    fun `refuses a parent directory also when it stays inside the root`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) { pathResolver.locate(rootId, "running/../plugins/config.yml") }
    }

    @Test
    fun `refuses backslashes and blank names in a path before looking at the disk`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.BadRequest) { pathResolver.locate(rootId, "servers\\lobby") }
        assertRefused(HttpStatusCode.BadRequest) { pathResolver.locate(rootId, "servers//lobby") }
        assertRefused(HttpStatusCode.BadRequest) { pathResolver.locate(rootId, "servers/ /lobby") }
        assertRefused(HttpStatusCode.Forbidden) { pathResolver.locate(rootId, "running/../../outside.txt") }
    }

    @Test
    fun `locating a path leaves reserved names, symbolic links and ignore rules to the disk check`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val outside = Files.createTempDirectory(tempDir, "file-browser-outside")
        Files.createSymbolicLink(root.resolve("linked"), outside)
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("secret.txt")
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        val reserved = pathResolver.locate(rootId, ".simplecloud/secret")
        val linked = pathResolver.locate(rootId, "linked/file.txt")
        val ignored = pathResolver.locate(rootId, "secret.txt")

        assertRefused(HttpStatusCode.Forbidden) { pathResolver.rejectProtected(reserved) }
        assertRefused(HttpStatusCode.Forbidden) { pathResolver.rejectProtected(linked) }
        assertRefused(HttpStatusCode.Forbidden) { pathResolver.rejectProtected(ignored) }
    }

    @Test
    fun `exposes install root even when configured after other roots`() {
        val installRoot = Files.createTempDirectory(tempDir, "file-browser-install-root")
        val otherRoot = Files.createTempDirectory(tempDir, "file-browser-other-root")
        val pathResolver = FileBrowserPathResolver(
            configuredRoots = listOf(otherRoot, installRoot),
            installDirectory = installRoot,
        )

        assertEquals(installRoot.toString(), pathResolver.publicRoots.first().path)
        assertEquals(pathResolver.publicRoots.first().id, pathResolver.installRootId)
    }

    @Test
    fun `requires configured roots to include install root`() {
        val installRoot = Files.createTempDirectory(tempDir, "file-browser-install-root")
        val otherRoot = Files.createTempDirectory(tempDir, "file-browser-other-root")

        assertFailsWith<IllegalStateException> {
            FileBrowserPathResolver(
                configuredRoots = listOf(otherRoot),
                installDirectory = installRoot,
            )
        }
    }

    @Test
    fun `assigns unique ids for roots with colliding names`() {
        val parentA = Files.createTempDirectory(tempDir, "file-browser-root-a")
        val parentB = Files.createTempDirectory(tempDir, "file-browser-root-b")
        val firstRoot = parentA.resolve("server").createDirectories()
        val secondRoot = parentB.resolve("server").createDirectories()

        val pathResolver = FileBrowserPathResolver(listOf(firstRoot, secondRoot))
        val rootIds = pathResolver.publicRoots.map { it.id }

        assertEquals(listOf("server", "server-2"), rootIds)
    }

    @Test
    fun `assigns increasing suffixes until a root id is free`() {
        val firstRoot = Files.createTempDirectory(tempDir, "file-browser-root-a").resolve("server").createDirectories()
        val secondRoot = Files.createTempDirectory(tempDir, "file-browser-root-b").resolve("server").createDirectories()
        val thirdRoot = Files.createTempDirectory(
            tempDir,
            "file-browser-root-c",
        ).resolve("server-2").createDirectories()
        val fourthRoot = Files.createTempDirectory(tempDir, "file-browser-root-d").resolve("server").createDirectories()
        val unnamedRoot = Files.createTempDirectory(tempDir, "file-browser-root-e").resolve("---").createDirectories()

        val pathResolver = FileBrowserPathResolver(listOf(firstRoot, secondRoot, thirdRoot, fourthRoot, unnamedRoot))

        assertEquals(
            listOf("server", "server-2", "server-2-2", "server-3", "root"),
            pathResolver.publicRoots.map { it.id },
        )
    }

    @Test
    fun `rejects symbolic link roots`() {
        val target = Files.createTempDirectory(tempDir, "file-browser-root-target")
        val link = Files.createTempDirectory(tempDir, "file-browser-root-link").resolve("root")
        Files.createSymbolicLink(link, target)

        val error = assertFailsWith<IllegalArgumentException> {
            FileBrowserPathResolver(listOf(link))
        }

        assertEquals("File browser root must not be a symbolic link: $link", error.message)
    }

    @Test
    fun `rejects paths below a symbolic link inside a root`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val outside = Files.createTempDirectory(tempDir, "file-browser-outside")
        Files.createDirectories(root.resolve("plugins"))
        Files.createSymbolicLink(root.resolve("plugins/linked"), outside)
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "plugins/linked/file.txt")
        }
        assertEquals(root.resolve("plugins/other.txt"), pathResolver.resolve(rootId, "plugins/other.txt").absolute)
    }

    @Test
    fun `resolves directory under most specific configured root`() {
        val parentRoot = Files.createTempDirectory(tempDir, "file-browser-root")
        val nestedRoot = parentRoot.resolve("running").createDirectories()
        val serverDirectory = nestedRoot.resolve("persistent/proxy").createDirectories()

        val pathResolver = FileBrowserPathResolver(listOf(parentRoot, nestedRoot))
        val nestedRootId = pathResolver.publicRoots.single { it.path == nestedRoot.toString() }.id

        val response = pathResolver.resolveDirectoryUnderAnyRoot(serverDirectory)

        assertEquals(nestedRootId, response?.root)
        assertEquals("persistent/proxy", response?.path)
    }

    @Test
    fun `does not ignore unrelated public paths`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("secret.txt")
        root.resolve("public").createDirectories()

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertEquals(root.resolve("public"), pathResolver.resolve(rootId, "public").absolute)
    }

    @Test
    fun `reads the ignore file again on every request, even with an unchanged modification time`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val ignoreFile = root.resolve(FileBrowserIgnoreRules.FILE_NAME)
        ignoreFile.writeText("first.txt")
        root.resolve("first.txt").createFile()
        root.resolve("second.txt").createFile()

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "first.txt")
        }
        assertEquals(root.resolve("second.txt").normalize(), pathResolver.resolve(rootId, "second.txt").absolute)

        val modifiedBefore = Files.getLastModifiedTime(ignoreFile)
        ignoreFile.writeText("second.txt")
        // A cache keyed by the modification time would keep the old rules.
        Files.setLastModifiedTime(ignoreFile, modifiedBefore)

        assertEquals(root.resolve("first.txt").normalize(), pathResolver.resolve(rootId, "first.txt").absolute)
        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "second.txt")
        }
    }

    @Test
    fun `supports ignore files in subdirectories`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("plugins").createDirectories()
        root.resolve("plugins/${FileBrowserIgnoreRules.FILE_NAME}").writeText("secret.jar")
        root.resolve("plugins/secret.jar").createFile()
        root.resolve("plugins/public.jar").createFile()

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "plugins/secret.jar")
        }
        assertEquals(
            root.resolve("plugins/public.jar").normalize(),
            pathResolver.resolve(rootId, "plugins/public.jar").absolute,
        )
    }

    @Test
    fun `leading slash anchors ignore file pattern to current scope`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("/secret.jar")
        root.resolve("secret.jar").createFile()
        root.resolve("plugins").createDirectories()
        root.resolve("plugins/secret.jar").createFile()

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "secret.jar")
        }
        assertEquals(
            root.resolve("plugins/secret.jar").normalize(),
            pathResolver.resolve(rootId, "plugins/secret.jar").absolute,
        )
    }

    @Test
    fun `leading slash anchors nested ignore file pattern to nested scope`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val plugins = root.resolve("plugins").createDirectories()
        plugins.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("/secret.jar")
        plugins.resolve("secret.jar").createFile()
        plugins.resolve("nested").createDirectories()
        plugins.resolve("nested/secret.jar").createFile()

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "plugins/secret.jar")
        }
        assertEquals(
            plugins.resolve("nested/secret.jar").normalize(),
            pathResolver.resolve(rootId, "plugins/nested/secret.jar").absolute,
        )
    }

    @Test
    fun `reads a nested ignore file again on every request, even with an unchanged modification time`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val plugins = root.resolve("plugins").createDirectories()
        val ignoreFile = plugins.resolve(FileBrowserIgnoreRules.FILE_NAME)
        ignoreFile.writeText("first.jar")
        plugins.resolve("first.jar").createFile()
        plugins.resolve("second.jar").createFile()

        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "plugins/first.jar")
        }
        assertEquals(
            plugins.resolve("second.jar").normalize(),
            pathResolver.resolve(rootId, "plugins/second.jar").absolute,
        )

        val modifiedBefore = Files.getLastModifiedTime(ignoreFile)
        ignoreFile.writeText("second.jar")
        // A cache keyed by the modification time would keep the old rules.
        Files.setLastModifiedTime(ignoreFile, modifiedBefore)

        assertEquals(
            plugins.resolve("first.jar").normalize(),
            pathResolver.resolve(rootId, "plugins/first.jar").absolute,
        )
        assertRefused(HttpStatusCode.Forbidden) {
            pathResolver.resolve(rootId, "plugins/second.jar")
        }
    }

    @Test
    fun `permission targets name the path that was resolved`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("servers /lobby").createDirectories()
        val pathResolver = FileBrowserPathResolver(listOf(root))
        val rootId = pathResolver.publicRoots.single().id

        val spaced = pathResolver.resolve(rootId, "servers /lobby/x")

        assertEquals(root.resolve("servers /lobby/x"), spaced.absolute)
        assertEquals("servers /lobby/x", spaced.permissionTarget.path)
    }

    private fun assertRefused(status: HttpStatusCode, resolve: () -> Unit) {
        val error = assertFailsWith<RestApiRequestException>(block = resolve)
        assertEquals(status, error.status)
    }
}
