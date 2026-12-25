package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRules
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileMaterializer
import app.simplecloud.serverhost.runtime.secrets.files.materialize
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class FileBrowserPathOperationsTest {

    @TempDir
    lateinit var tempDir: Path

    private val secretAccess = SecretFileAccessCoordinator()

    @Test
    fun `does not create directory ignored by directory only rule`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("secrets/")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.createDirectory(rootId, "secrets")
        }

        assertEquals(HttpStatusCode.Forbidden, error.status)
        assertFalse(Files.exists(root.resolve("secrets")))
    }

    @Test
    fun `does not delete directory containing ignored descendants`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("public/secret.txt")
        Files.createDirectories(root.resolve("public"))
        root.resolve("public/secret.txt").writeText("hidden")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.delete(rootId, "public")
        }

        assertEquals(HttpStatusCode.Forbidden, error.status)
        assertTrue(Files.exists(root.resolve("public/secret.txt")))
    }

    @Test
    fun `does not move directory containing ignored descendants`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("public/secret.txt")
        Files.createDirectories(root.resolve("public"))
        root.resolve("public/secret.txt").writeText("hidden")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.move(rootId, "public", "renamed")
        }

        assertEquals(HttpStatusCode.Forbidden, error.status)
        assertTrue(Files.exists(root.resolve("public/secret.txt")))
        assertFalse(Files.exists(root.resolve("renamed")))
    }

    @Test
    fun `moving a managed file preserves its secret identities`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory.resolve("config"))
        serverDirectory.resolve("credentials.yml").writeText("username: '{{ secrets.username }}'\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("username" to "admin"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        service.move(
            rootId,
            "running/persistent/lobby/credentials.yml",
            "running/persistent/lobby/config/credentials.yml",
        )
        val response = service.readText(rootId, "running/persistent/lobby/config/credentials.yml")

        assertEquals("username: '{{ secrets.username }}'\n", response.content)
        assertEquals("username", response.secretReferences.single().secret)
    }

    @Test
    fun `does not move onto an existing file or an existing empty directory`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("source.txt").writeText("source")
        root.resolve("existing.txt").writeText("existing")
        val emptyDirectory = Files.createDirectories(root.resolve("empty"))
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val ontoFile = assertFailsWith<RestApiRequestException> {
            service.move(service.rootId, "source.txt", "existing.txt")
        }
        val ontoEmptyDirectory = assertFailsWith<RestApiRequestException> {
            service.move(service.rootId, "source.txt", "empty")
        }

        assertEquals(HttpStatusCode.Conflict, ontoFile.status)
        assertEquals(HttpStatusCode.Conflict, ontoEmptyDirectory.status)
        assertEquals("existing", root.resolve("existing.txt").readText())
        assertTrue(Files.isDirectory(emptyDirectory))
        assertEquals(emptyList(), Files.list(emptyDirectory).use { entries -> entries.toList() })
        assertEquals("source", root.resolve("source.txt").readText())
    }

    @Test
    fun `does not move a directory onto a path a directory-only rule ignores`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve(FileBrowserIgnoreRules.FILE_NAME).writeText("logs/")
        Files.createDirectories(root.resolve("old-logs"))
        root.resolve("old-logs/latest.log").writeText("log")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val error = assertFailsWith<RestApiRequestException> {
            service.move(service.rootId, "old-logs", "logs")
        }

        assertEquals(HttpStatusCode.Forbidden, error.status)
        assertTrue(Files.exists(root.resolve("old-logs/latest.log")))
        assertFalse(Files.exists(root.resolve("logs")))
    }

    @Test
    fun `does not move a secret-managed file out of its server directory`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = Files.createDirectories(root.resolve("running/persistent/lobby"))
        val credentials = serverDirectory.resolve("credentials.yml")
        credentials.writeText("token={{ secrets.token }}\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "plaintext-token"))
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val error = assertFailsWith<RestApiRequestException> {
            service.move(service.rootId, "running/persistent/lobby/credentials.yml", "credentials.yml")
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertTrue(Files.exists(credentials))
        assertFalse(Files.exists(root.resolve("credentials.yml")))
    }
}
