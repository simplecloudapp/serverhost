package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class FileBrowserServerDirectoriesTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `persistent server directory only resolves from running persistent directory`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("persistent/lobby"))
        Files.createDirectories(root.resolve("running/persistent/proxy"))
        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            serverhostDirectory = root,
        )

        val response = service.persistentServerDirectory("proxy")
        val error = assertFailsWith<RestApiRequestException> {
            service.persistentServerDirectory("lobby")
        }

        assertEquals("running/persistent/proxy", response.path)
        assertEquals(HttpStatusCode.NotFound, error.status)
    }

    @Test
    fun `persistent server directory starts from serverhost working directory`() {
        val otherRoot = Files.createTempDirectory(tempDir, "file-browser-other-root")
        val serverhostRoot = Files.createTempDirectory(tempDir, "file-browser-serverhost-root")
        Files.createDirectories(otherRoot.resolve("running/persistent/proxy"))
        Files.createDirectories(serverhostRoot.resolve("running/persistent/proxy"))
        val pathResolver = FileBrowserPathResolver(listOf(otherRoot, serverhostRoot))
        val service = TestFileBrowser(tempDir, pathResolver, serverhostDirectory = serverhostRoot)
        val serverhostRootPath = serverhostRoot.toAbsolutePath().normalize().toString()
        val expectedRootId = pathResolver.publicRoots.single { root -> root.path == serverhostRootPath }.id

        val response = service.persistentServerDirectory("proxy")

        assertEquals(expectedRootId, response.root)
        assertEquals("running/persistent/proxy", response.path)
    }

    @Test
    fun `refuses persistent server names that are not a single path segment`() {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        Files.createDirectories(root.resolve("running/persistent/proxy"))
        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            serverhostDirectory = root,
        )

        for (name in listOf("..", ".", " ", "proxy/..", "..\\proxy")) {
            val error = assertFailsWith<RestApiRequestException>(name) {
                service.persistentServerDirectory(name)
            }
            assertEquals(HttpStatusCode.BadRequest, error.status, name)
        }
    }
}
