package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.FileBrowserRequestException
import app.simplecloud.serverhost.runtime.secrets.Sha256
import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretValueBinding
import app.simplecloud.serverhost.runtime.secrets.files.PlaceholderScan
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileEditorView
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileManifestStore
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileMaterializer
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileReferenceStatus
import app.simplecloud.serverhost.runtime.secrets.files.SecretValueBinding
import app.simplecloud.serverhost.runtime.secrets.files.materialize
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.io.TempDir
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.*

class FileBrowserTransfersTest {

    @TempDir
    lateinit var tempDir: Path

    private val secretAccess = SecretFileAccessCoordinator()

    @Test
    fun `does not replace existing non-empty file with empty content`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val file = root.resolve("server.properties")
        file.writeText("motd=SimpleCloud")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.write(rootId, "server.properties", ByteReadChannel(ByteArray(0)))
        }

        assertEquals(HttpStatusCode.BadRequest, error.status)
        assertEquals("motd=SimpleCloud", file.readText())
    }

    @Test
    fun `replaces existing file after fully receiving content`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val file = root.resolve("server.properties")
        file.writeText("motd=Old")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        service.write(rootId, "server.properties", ByteReadChannel("motd=New"))

        assertEquals("motd=New", file.readText())
    }

    @Test
    fun `writes chunked upload to temp file and replaces target when complete`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val file = root.resolve("plugins/big-plugin.jar")
        val uploadDirectory = Files.createTempDirectory(tempDir, "file-browser-uploads")

        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            secretAccess,
            chunkUploads = FileBrowserChunkUploadManager(uploadDirectory),
        )
        val rootId = service.rootId

        val first = service.writeChunk(
            rootId = rootId,
            path = "plugins/big-plugin.jar",
            uploadId = "upload-test-1",
            offset = 0,
            totalBytes = 11,
            channel = ByteReadChannel("hello "),
        )
        val second = service.writeChunk(
            rootId = rootId,
            path = "plugins/big-plugin.jar",
            uploadId = "upload-test-1",
            offset = 6,
            totalBytes = 11,
            channel = ByteReadChannel("world"),
        )

        assertFalse(first.complete)
        assertTrue(second.complete)
        assertEquals("hello world", file.readText())
        assertEquals(emptyList(), listFiles(uploadDirectory))
    }

    @Test
    fun `completing a chunked upload leaves no staging file next to the target`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val pluginsDirectory = Files.createDirectories(root.resolve("plugins"))
        val uploadDirectory = Files.createTempDirectory(tempDir, "file-browser-uploads")
        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            secretAccess,
            chunkUploads = FileBrowserChunkUploadManager(uploadDirectory),
        )

        val upload = service.writeChunk(
            service.rootId,
            "plugins/plugin.jar",
            "upload-1",
            0,
            5,
            ByteReadChannel("jar!!"),
        )

        assertTrue(upload.complete)
        assertEquals("jar!!", pluginsDirectory.resolve("plugin.jar").readText())
        assertEquals(listOf(pluginsDirectory.resolve("plugin.jar")), listFiles(pluginsDirectory))
    }

    // Creating the staging file fails in a folder the serverhost may not write to.
    @Test
    fun `a chunked upload whose staging file can't be created deletes its temp file`() = runTest {
        // Root may write anyway.
        assumeFalse(System.getProperty("user.name") == "root")
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val pluginsDirectory = Files.createDirectories(root.resolve("plugins"))
        val uploadDirectory = Files.createTempDirectory(tempDir, "file-browser-uploads")
        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            secretAccess,
            chunkUploads = FileBrowserChunkUploadManager(uploadDirectory),
        )

        pluginsDirectory.toFile().setWritable(false)
        try {
            assertFails {
                service.writeChunk(service.rootId, "plugins/plugin.jar", "upload-1", 0, 5, ByteReadChannel("jar!!"))
            }
        } finally {
            pluginsDirectory.toFile().setWritable(true)
        }

        assertEquals(emptyList(), listFiles(uploadDirectory))
        assertEquals(emptyList(), listFiles(pluginsDirectory))
    }

    // Staging creates this run's entries first, as it removes the leftovers of earlier runs.
    @Test
    fun `staging entries of every shape are hidden from listings and refused as request paths`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val uploadOfThisRun = FileBrowserStaging.removeLeftoversAndCreateFile(root, StagingFileKind.UPLOAD)
        val compressOfThisRun = FileBrowserStaging.removeLeftoversAndCreateFile(root, StagingFileKind.COMPRESS)
        val extractOfThisRun = FileBrowserStaging.removeLeftoversAndCreateDirectory(root)
        root.resolve(OTHER_RUN_UPLOAD).writeText("half an upload")
        root.resolve(OTHER_RUN_COMPRESS).writeText("half an archive")
        Files.createDirectories(root.resolve(OTHER_RUN_EXTRACT))
        root.resolve(RELEASED_UPLOAD_FILE).writeText("half an upload")
        root.resolve(RELEASED_EXTRACT_FILE).writeText("half an extracted file")
        root.resolve(RELEASED_COMPRESS_FILE).writeText("half an archive")
        root.resolve("visible.txt").writeText("visible")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val namesOfThisRun = listOf(uploadOfThisRun, compressOfThisRun, extractOfThisRun).map { path ->
            path.fileName.toString()
        }
        val stagingNames = namesOfThisRun +
            listOf(
                OTHER_RUN_UPLOAD,
                OTHER_RUN_COMPRESS,
                OTHER_RUN_EXTRACT,
                RELEASED_UPLOAD_FILE,
                RELEASED_EXTRACT_FILE,
                RELEASED_COMPRESS_FILE,
            )

        val listed = service.list(service.rootId, "").entries.map { entry -> entry.name }

        assertEquals(listOf("visible.txt"), listed)
        for (stagingName in stagingNames) {
            val error = assertFailsWith<RestApiRequestException> { service.delete(service.rootId, stagingName) }
            assertEquals(HttpStatusCode.Forbidden, error.status, stagingName)
        }
    }

    // No version wrote a compress staging file or an extract staging directory without a run ID.
    @Test
    fun `the staging shapes no version wrote stay visible, manageable and are never removed`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val compressFileWithoutRunId = ".compress-4713.tmp"
        val extractDirectoryWithoutRunId = ".extract-4712"
        root.resolve(compressFileWithoutRunId).writeText("a plugin's file")
        Files.createDirectories(root.resolve(extractDirectoryWithoutRunId))
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        service.write(service.rootId, "server.properties", ByteReadChannel("motd=New"))
        val listed = service.list(service.rootId, "").entries.map { entry -> entry.name }
        service.delete(service.rootId, compressFileWithoutRunId)

        val expectedListing = listOf(compressFileWithoutRunId, extractDirectoryWithoutRunId, "server.properties")
        assertEquals(expectedListing, listed.sorted())
        assertFalse(root.resolve(compressFileWithoutRunId).exists())
        assertTrue(root.resolve(extractDirectoryWithoutRunId).exists())
    }

    @Test
    fun `a name that only starts like a staging name stays visible, manageable and is never removed`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val lookalikes = listOf(".upload-queue.json", ".extract-cache", ".compress-1.tmp.bak", ".upload-4711.tmp.old")
        for (lookalike in lookalikes) {
            root.resolve(lookalike).writeText("a plugin's file")
        }
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        service.write(service.rootId, "server.properties", ByteReadChannel("motd=New"))
        val listed = service.list(service.rootId, "").entries.map { entry -> entry.name }
        service.delete(service.rootId, ".upload-queue.json")

        assertEquals((lookalikes + "server.properties").sorted(), listed.sorted())
        assertFalse(root.resolve(".upload-queue.json").exists())
        assertTrue(root.resolve(".extract-cache").exists())
    }

    @Test
    fun `a directory with staging leftovers can still be deleted, moved and compressed`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        for (name in listOf("deleted", "moved", "compressed")) {
            val directory = Files.createDirectories(root.resolve(name))
            directory.resolve("server.properties").writeText("motd=$name")
            directory.resolve(RELEASED_UPLOAD_FILE).writeText("half an upload")
            Files.createDirectories(directory.resolve("$OTHER_RUN_EXTRACT/plugins"))
        }
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        service.delete(service.rootId, "deleted")
        service.move(service.rootId, "moved", "renamed")
        service.compress(service.rootId, "compressed", "compressed.zip", replace = false)

        assertFalse(root.resolve("deleted").exists())
        assertEquals("motd=moved", root.resolve("renamed/server.properties").readText())
        val archivedNames = listZipEntryNames(root.resolve("compressed.zip"))
        assertEquals(listOf("server.properties"), archivedNames)
    }

    @Test
    fun `staging in a directory removes the staging leftovers of earlier runs only`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val leftoverUpload = root.resolve(RELEASED_UPLOAD_FILE)
        leftoverUpload.writeText("half an upload")
        val otherRunUpload = root.resolve(OTHER_RUN_UPLOAD)
        otherRunUpload.writeText("half an upload")
        val leftoverExtraction = Files.createDirectories(root.resolve("$OTHER_RUN_EXTRACT/plugins"))
        leftoverExtraction.resolve("plugin.jar").writeText("half an extraction")
        val stagedByThisRun = FileBrowserStaging.removeLeftoversAndCreateFile(root, StagingFileKind.UPLOAD)
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        service.write(service.rootId, "server.properties", ByteReadChannel("motd=New"))

        assertEquals("motd=New", root.resolve("server.properties").readText())
        assertFalse(leftoverUpload.exists())
        assertFalse(otherRunUpload.exists())
        assertFalse(root.resolve(OTHER_RUN_EXTRACT).exists())
        assertTrue(stagedByThisRun.exists())
    }

    @Test
    fun `rejects a chunk whose offset does not match the upload progress`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        service.writeChunk(
            rootId = rootId,
            path = "plugins/big-plugin.jar",
            uploadId = "upload-test-2",
            offset = 0,
            totalBytes = 11,
            channel = ByteReadChannel("hello "),
        )

        val error = assertFailsWith<RestApiRequestException> {
            service.writeChunk(
                rootId = rootId,
                path = "plugins/big-plugin.jar",
                uploadId = "upload-test-2",
                offset = 7,
                totalBytes = 11,
                channel = ByteReadChannel("wor"),
            )
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals("Chunk offset does not match upload progress", error.message)
    }

    @Test
    fun `rejects chunked upload when upload id is reused for a different file`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        service.writeChunk(
            rootId = rootId,
            path = "plugins/first.jar",
            uploadId = "upload-test-3",
            offset = 0,
            totalBytes = 11,
            channel = ByteReadChannel("hello "),
        )

        val error = assertFailsWith<RestApiRequestException> {
            service.writeChunk(
                rootId = rootId,
                path = "plugins/second.jar",
                uploadId = "upload-test-3",
                offset = 6,
                totalBytes = 11,
                channel = ByteReadChannel("world"),
            )
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
    }

    @Test
    fun `removes stale chunked upload temp files after expiry`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val uploadDirectory = Files.createTempDirectory(tempDir, "file-browser-uploads")
        val clock = MutableClock(Instant.parse("2026-05-19T12:00:00Z"))
        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            secretAccess,
            chunkUploads = FileBrowserChunkUploadManager(
                uploadDirectory = uploadDirectory,
                uploadExpiresAfter = Duration.ofMinutes(30),
                clock = clock,
            ),
        )
        val rootId = service.rootId

        service.writeChunk(
            rootId = rootId,
            path = "plugins/old.jar",
            uploadId = "upload-test-4",
            offset = 0,
            totalBytes = 11,
            channel = ByteReadChannel("hello "),
        )
        assertEquals(1, listFiles(uploadDirectory).size)

        clock.currentInstant = clock.currentInstant.plus(Duration.ofMinutes(31))
        service.writeChunk(
            rootId = rootId,
            path = "plugins/new.jar",
            uploadId = "upload-test-5",
            offset = 0,
            totalBytes = 11,
            channel = ByteReadChannel("hello "),
        )

        assertEquals(1, listFiles(uploadDirectory).size)
    }

    @Test
    fun `editing persistent files preserves the ledger and marks the file for inspection`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        val manifest = serverDirectory.resolve(".simplecloud/secrets/manifest.yml")
        Files.createDirectories(manifest.parent)
        manifest.writeText("version: 1\nfiles: []\n")
        Files.createDirectories(serverDirectory.resolve("plugins/example"))

        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        service.write(
            rootId,
            "running/persistent/lobby/plugins/example/config.yml",
            ByteReadChannel("token={{ secrets.API_TOKEN }}"),
        )

        assertTrue(manifest.exists())
        assertTrue(manifest.readText().contains("plugins/example/config.yml"))
        assertEquals(
            "token={{ secrets.API_TOKEN }}",
            service.readText(rootId, "running/persistent/lobby/plugins/example/config.yml").content,
        )
    }

    @Test
    fun `managed file without reconciliation metadata never exposes plaintext`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        val manifest = serverDirectory.resolve(".simplecloud/secrets/manifest.yml")
        Files.createDirectories(manifest.parent)
        manifest.writeText("version: 1\nfiles:\n  - path: credentials.yml\n")
        serverDirectory.resolve("credentials.yml").writeText("username=admin\n")
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<FileBrowserRequestException> {
            service.readText(rootId, "running/persistent/lobby/credentials.yml")
        }
        val downloadError = assertFailsWith<FileBrowserRequestException> {
            service.openDownload(rootId, "running/persistent/lobby/credentials.yml")
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals(HttpStatusCode.Conflict, downloadError.status)
    }

    @Test
    fun `saving an editor placeholder view remains readable and rotates on next application`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("credentials.yml")
        val template = "username: '{{ secrets.username }}'\n"
        file.writeText(template)
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("username" to "admin"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val browserPath = "running/persistent/lobby/credentials.yml"

        val editorContent = service.readText(rootId, browserPath).content
        service.write(rootId, browserPath, ByteReadChannel(editorContent))

        assertEquals(template, service.readText(rootId, browserPath).content)
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("username" to "root"))
        assertEquals("username: 'root'\n", file.readText())
        assertEquals(template, service.readText(rootId, browserPath).content)
    }

    @Test
    fun `editing a repository URL preserves its secret through repeated saves and rotation`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("alpacker.yml")
        val template = """
            bundles:
              - name: default
                resources:
                  - repository: 'https://user:{{ secrets.GITHUB_PAT }}@github.com/example/typo.git'
        """.trimIndent() + "\n"
        file.writeText(template)
        val materializer = SecretFileMaterializer(secretAccess)
        materializer.materialize(serverDirectory, mapOf("GITHUB_PAT" to "first-test-token"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val browserPath = "running/persistent/lobby/alpacker.yml"
        val corrected = template.replace("typo.git", "resourcepack.git")
        val updated = corrected.replace("https://user:", "https://correct-user:")

        for (content in listOf(corrected, updated)) {
            service.write(rootId, browserPath, ByteReadChannel(content))
            assertEquals(content, file.readText())
            assertEquals(content, service.readText(rootId, browserPath).content)
            assertEquals(content, readDownload(service.openDownload(rootId, browserPath)))
        }

        materializer.materialize(serverDirectory, mapOf("GITHUB_PAT" to "rotated-test-token"))

        assertEquals(updated.replace("{{ secrets.GITHUB_PAT }}", "rotated-test-token"), file.readText())
        val response = service.readText(rootId, browserPath)
        assertEquals(updated, response.content)
        assertEquals("GITHUB_PAT", response.secretReferences.single().secret)
        assertEquals(SecretFileReferenceStatus.RESOLVED, response.secretReferences.single().status)
        service.write(rootId, browserPath, ByteReadChannel(corrected))
        assertEquals(corrected, service.readText(rootId, browserPath).content)
    }

    @Test
    fun `URL edits do not allow removing renaming or relocating secret references after a save`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("alpacker.yml")
        val template = "repository: 'https://user:{{ secrets.GITHUB_PAT }}@github.com/example/typo.git'\n"
        file.writeText(template)
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("GITHUB_PAT" to "test-token"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val browserPath = "running/persistent/lobby/alpacker.yml"
        val corrected = template.replace("typo.git", "resourcepack.git")
        service.write(rootId, browserPath, ByteReadChannel(corrected))
        val manifest = serverDirectory.resolve(SecretFileManifestStore.relativePath)
        val savedManifest = manifest.readText()
        val invalidEdits = listOf(
            corrected.replace("{{ secrets.GITHUB_PAT }}", "test-token"),
            corrected.replace("secrets.GITHUB_PAT", "secrets.OTHER"),
            corrected.replace("secrets.GITHUB_PAT", "env.GITHUB_PAT"),
            corrected.replace("repository:", "other-repository:"),
            "# {{ secrets.GITHUB_PAT }}\n" + corrected.replace("{{ secrets.GITHUB_PAT }}", "test-token"),
            corrected.replace("{{ secrets.GITHUB_PAT }}", "test-token") + "backup: '{{ secrets.GITHUB_PAT }}'\n",
        )

        for (content in invalidEdits) {
            val error = assertFailsWith<RestApiRequestException> {
                service.write(rootId, browserPath, ByteReadChannel(content))
            }
            assertEquals(HttpStatusCode.Conflict, error.status)
            assertEquals(corrected, file.readText())
            assertEquals(savedManifest, manifest.readText())
            assertEquals(corrected, service.readText(rootId, browserPath).content)
        }
    }

    @Test
    fun `chunked repository URL edits update the secret template`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("alpacker.yml")
        val template = "repository: 'https://user:{{ secrets.GITHUB_PAT }}@github.com/example/typo.git'\n"
        file.writeText(template)
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("GITHUB_PAT" to "test-token"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val browserPath = "running/persistent/lobby/alpacker.yml"
        val corrected = template.replace("typo.git", "resourcepack.git")
        val bytes = corrected.toByteArray()
        val split = bytes.size / 2

        service.writeChunk(
            rootId,
            browserPath,
            "secret-url-edit",
            0,
            bytes.size.toLong(),
            ByteReadChannel(bytes.copyOfRange(0, split)),
        )
        service.writeChunk(
            rootId,
            browserPath,
            "secret-url-edit",
            split.toLong(),
            bytes.size.toLong(),
            ByteReadChannel(bytes.copyOfRange(split, bytes.size)),
        )

        assertEquals(corrected, service.readText(rootId, browserPath).content)
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("GITHUB_PAT" to "rotated-test-token"))
        assertEquals(corrected.replace("{{ secrets.GITHUB_PAT }}", "rotated-test-token"), file.readText())
        assertEquals(corrected, service.readText(rootId, browserPath).content)
    }

    @Test
    fun `saving an environment placeholder view preserves its source and refreshes the value`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("credentials.yml")
        val template = "username: '{{ env.USERNAME }}'\n"
        file.writeText(template)
        SecretFileMaterializer(secretAccess).materialize(
            serverDirectory,
            emptyMap(),
            environmentVariables = mapOf("USERNAME" to "admin"),
        )
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val browserPath = "running/persistent/lobby/credentials.yml"

        val editorContent = service.readText(rootId, browserPath).content
        service.write(rootId, browserPath, ByteReadChannel(editorContent))

        assertEquals(template, service.readText(rootId, browserPath).content)
        SecretFileMaterializer(secretAccess).materialize(
            serverDirectory,
            emptyMap(),
            environmentVariables = mapOf("USERNAME" to "root"),
        )
        assertEquals("username: 'root'\n", file.readText())
        assertEquals(template, service.readText(rootId, browserPath).content)
    }

    @Test
    fun `rejects a placeholder moved away from its semantic path before replacing the file`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("credentials.yml")
        file.writeText("token: '{{ secrets.token }}'\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "admin"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val browserPath = "running/persistent/lobby/credentials.yml"

        val error = assertFailsWith<RestApiRequestException> {
            service.write(
                rootId,
                browserPath,
                ByteReadChannel("# {{ secrets.token }}\ntoken: admin\n"),
            )
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals("token: 'admin'\n", file.readText())
        val response = service.readText(rootId, browserPath)
        assertFalse(response.content.contains("admin"))
        assertEquals(
            "{{ secrets.token }}",
            ConfiguratorType.YML.format.readValues(
                response.content,
            )?.get(listOf("token")),
        )
    }

    @Test
    fun `rejects ambiguous edits to exact-only secret files before replacing them`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("credentials.conf")
        file.writeText("token={{ secrets.token }}\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "admin"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<RestApiRequestException> {
            service.write(
                rootId,
                "running/persistent/lobby/credentials.conf",
                ByteReadChannel("# {{ secrets.token }}\ntoken=admin\n"),
            )
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals("token=admin\n", file.readText())
        assertEquals(
            "token={{ secrets.token }}\n",
            service.readText(rootId, "running/persistent/lobby/credentials.conf").content,
        )
    }

    @Test
    fun `download returns the placeholder view for secret-managed files`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("credentials.yml")
        val template = "token={{ secrets.token }}\n"
        file.writeText(template)
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "plaintext-token"))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val editorContent = service.readText(rootId, "running/persistent/lobby/credentials.yml").content

        val download = service.openDownload(rootId, "running/persistent/lobby/credentials.yml")
        val downloadedContent = readDownload(download)

        assertIs<FileDownload.PlaceholderText>(download)
        assertEquals("credentials.yml", download.fileName)
        assertEquals(editorContent, downloadedContent)
        assertEquals(template, downloadedContent)
        assertFalse(downloadedContent.contains("plaintext-token"))

        assertEquals("token=plaintext-token\n", file.readText())
    }

    @Test
    fun `secret values that resemble placeholders are never treated as editor content`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val file = serverDirectory.resolve("credentials.txt")
        val template = "token={{ secrets.token }}\n"
        val secret = "prefix {{ secrets.token }} suffix"
        file.writeText(template)
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to secret))
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val response = service.readText(rootId, "running/persistent/lobby/credentials.txt")

        assertEquals(template, response.content)
        assertFalse(response.content.contains("prefix"))
        assertFalse(response.content.contains("suffix"))
    }

    @Test
    fun `a download sends the file it opened when the file is replaced afterwards`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val source = root.resolve("readme.txt")
        source.writeText("before")
        val replacement = root.resolve("replacement.txt")
        replacement.writeText("after")
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val download = service.openDownload(service.rootId, "readme.txt")
        // A materialization replaces a file the same way: a new file moved over the old one.
        Files.move(replacement, source, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)

        assertIs<FileDownload.OpenFile>(download)
        assertEquals("readme.txt", download.fileName)
        assertEquals("before", readDownload(download))
        assertEquals("after", source.readText())
    }

    @Test
    fun `refuses to read a file above the text limit as text`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val limit = FileBrowserLimits.DEFAULT.maxTextReadBytes
        Files.write(root.resolve("at-limit.txt"), ByteArray(limit.toInt()) { 'a'.code.toByte() })
        Files.write(root.resolve("above-limit.txt"), ByteArray(limit.toInt() + 1) { 'a'.code.toByte() })
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)

        val atLimit = service.readText(service.rootId, "at-limit.txt")
        val error = assertFailsWith<RestApiRequestException> {
            service.readText(service.rootId, "above-limit.txt")
        }

        assertEquals(5L * 1024L * 1024L, limit)
        assertEquals(limit, atLimit.content.length.toLong())
        assertEquals(HttpStatusCode.PayloadTooLarge, error.status)
        assertEquals("File is too large to read as text", error.message)
    }

    @Test
    fun `a file the manifest lists is refused when its view has no placeholder content, even if unmanaged`() {
        val unmanagedView = SecretFileEditorView(
            contentWithPlaceholders = null,
            references = emptyList(),
            containsManagedSecrets = false,
        )

        val error = assertFailsWith<FileBrowserRequestException> {
            FileBrowserTransfers.requirePlaceholderContent(unmanagedView)
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
    }

    @Test
    fun `file content API distinguishes equal secret values after yaml restructuring`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val credentials = serverDirectory.resolve("credentials.yml")
        val template =
            "credentials:\n" +
                "  username: '{{ secrets.username }}'\n" +
                "  database: '{{ secrets.database }}'\n"
        credentials.writeText(template)
        SecretFileMaterializer(secretAccess).materialize(
            serverDirectory,
            mapOf("username" to "admin", "database" to "admin"),
        )
        val service = TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId
        val filePath = "running/persistent/lobby/credentials.yml"

        val response = service.readText(rootId, filePath)

        assertEquals(template, response.content)
        assertFalse(response.content.contains("admin"))
        assertEquals(listOf("username", "database"), response.secretReferences.map { it.secret })
        assertEquals(
            listOf(listOf("credentials", "username"), listOf("credentials", "database")),
            response.secretReferences.map { it.configurationPath },
        )

        credentials.writeText(
            "credentials:\n" +
                "  database: admin\n" +
                "  username: admin\n",
        )

        val restructured = service.readText(rootId, filePath)

        assertFalse(restructured.content.contains("admin"))
        assertTrue(restructured.content.contains("{{ secrets.username }}"))
        assertTrue(restructured.content.contains("{{ secrets.database }}"))
        val referencesBySecret = restructured.secretReferences.associateBy { it.secret }
        assertEquals(SecretFileReferenceStatus.RESOLVED, referencesBySecret["username"]?.status)
        assertEquals(listOf("credentials", "username"), referencesBySecret["username"]?.configurationPath)
        assertEquals(SecretFileReferenceStatus.RESOLVED, referencesBySecret["database"]?.status)
        assertEquals(listOf("credentials", "database"), referencesBySecret["database"]?.configurationPath)

        credentials.writeText(
            "credentials:\n" +
                "  database: admin\n" +
                "  username: root\n",
        )
        SecretFileMaterializer(secretAccess).materialize(
            serverDirectory,
            mapOf("username" to "rotated-user", "database" to "service"),
        )
        val rotatedValues = ConfiguratorType.YML.format.readValues(
            credentials.readText(),
        ).orEmpty()
        assertEquals("root", rotatedValues[listOf("credentials", "username")])
        assertEquals("service", rotatedValues[listOf("credentials", "database")])
        val error = assertFailsWith<FileBrowserRequestException> {
            service.readText(rootId, filePath)
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals(
            SecretFileReferenceStatus.DRIFTED,
            error.secretReferences.single {
                it.secret == "username"
            }.status,
        )
    }

    @Test
    fun `structured placeholders outside scalar values fail closed`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val config = serverDirectory.resolve("config.yml")
        config.writeText("# token={{ secrets.token }}\ntoken: '{{ secrets.token }}'\n")

        assertFailsWith<IllegalArgumentException> {
            SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "admin"))
        }
    }

    @Test
    fun `placeholder at a different semantic path cannot make drifted content readable`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/lobby")
        Files.createDirectories(serverDirectory)
        val config = serverDirectory.resolve("config.yml")
        config.writeText("token: '{{ secrets.token }}'\n")
        SecretFileMaterializer(secretAccess).materialize(serverDirectory, mapOf("token" to "old-secret"))
        config.writeText("# {{ secrets.token }}\ntoken: server-owned-value\n")
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val error = assertFailsWith<FileBrowserRequestException> {
            service.readText(rootId, "running/persistent/lobby/config.yml")
        }

        assertEquals(HttpStatusCode.Conflict, error.status)
        assertEquals(SecretFileReferenceStatus.DRIFTED, error.secretReferences.single().status)
    }

    @Test
    fun `file content API exposes configurator-managed velocity secret as a reference`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        val serverDirectory = root.resolve("running/persistent/proxy")
        Files.createDirectories(serverDirectory)
        val forwardingSecret = serverDirectory.resolve("forwarding.secret")
        forwardingSecret.writeText("velocity-value")
        SecretFileMaterializer(secretAccess).materialize(
            serverDirectory = serverDirectory,
            secrets = mapOf("VELOCITY_SECRET" to "velocity-value"),
            configuredBindings = listOf(
                PendingSecretValueBinding(
                    file = forwardingSecret,
                    binding = SecretValueBinding(
                        type = ConfiguratorType.TXT,
                        configurationPath = emptyList(),
                        templateValue = "{{ secrets.VELOCITY_SECRET }}",
                        materializedValueSha256 = Sha256.hex("velocity-value"),
                        secretKeys = listOf("VELOCITY_SECRET"),
                    ),
                ),
            ),
            placeholderScan = PlaceholderScan.WHEN_MANIFEST_ASKS,
        )
        val service =
            TestFileBrowser.forRoot(tempDir, root, secretAccess)
        val rootId = service.rootId

        val response = service.readText(rootId, "running/persistent/proxy/forwarding.secret")

        assertEquals("{{ secrets.VELOCITY_SECRET }}", response.content)
        assertFalse(response.content.contains("velocity-value"))
        assertEquals("VELOCITY_SECRET", response.secretReferences.single().secret)
        assertEquals(SecretFileReferenceStatus.RESOLVED, response.secretReferences.single().status)
    }

    @Test
    fun `rejects uploads larger than the upload limit`() = runTest {
        val root = Files.createTempDirectory(tempDir, "file-browser-root")
        root.resolve("server.properties").writeText("motd=Old")
        val service = TestFileBrowser(
            tempDir,
            FileBrowserPathResolver(listOf(root)),
            secretAccess,
            limits = FileBrowserLimits.DEFAULT.copy(maxUploadBytes = 8),
        )
        val rootId = service.rootId

        service.write(rootId, "exact.txt", ByteReadChannel("12345678"))
        val error = assertFailsWith<RestApiRequestException> {
            service.write(rootId, "server.properties", ByteReadChannel("motd=Newer"))
        }

        assertEquals(HttpStatusCode.PayloadTooLarge, error.status)
        assertEquals("Upload is too large", error.message)
        assertEquals("12345678", root.resolve("exact.txt").readText())
        assertEquals("motd=Old", root.resolve("server.properties").readText())
    }

    private fun readDownload(download: FileDownload): String {
        return when (download) {
            is FileDownload.PlaceholderText -> download.content

            is FileDownload.OpenFile -> download.channel.use { channel ->
                Channels.newInputStream(channel).readBytes().decodeToString()
            }
        }
    }

    private fun listFiles(directory: Path): List<Path> {
        return Files.list(directory).use { stream ->
            stream.sorted().toList()
        }
    }

    private class MutableClock(var currentInstant: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneId.of("UTC")

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = currentInstant
    }

    private companion object {
        // The names of an upload staging file that versions before 94ba54d wrote, of an extract staging file that
        // released versions wrote, and of a compress staging file that versions from d16b745 until 94ba54d wrote.
        const val RELEASED_UPLOAD_FILE = ".upload-4711.tmp"
        const val RELEASED_EXTRACT_FILE = ".extract-4714.tmp"
        const val RELEASED_COMPRESS_FILE = ".archive-4715.tmp"

        // The names of the staging files and the extract staging directory of another serverhost run.
        const val OTHER_RUN_UPLOAD = ".upload-0b9e6f4e-3c1d-4a8b-9f2e-5d6c7b8a9e0f-4715.tmp"
        const val OTHER_RUN_COMPRESS = ".compress-0b9e6f4e-3c1d-4a8b-9f2e-5d6c7b8a9e0f-4716.tmp"
        const val OTHER_RUN_EXTRACT = ".extract-0b9e6f4e-3c1d-4a8b-9f2e-5d6c7b8a9e0f-4717"
    }
}
