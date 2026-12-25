package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.ChunkUploadResponse
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserDirectoryResponse
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntry
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserListResponse
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserTextResponse
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.FakeProcessHost
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import app.simplecloud.serverhost.runtime.test.testServerDirectories
import io.ktor.utils.io.ByteReadChannel
import org.apache.commons.compress.archivers.zip.ZipFile
import java.nio.file.Files
import java.nio.file.Path

/**
 * The file browser operations, called the way the HTTP edge calls them: every request path is resolved first, and
 * the operation gets the resolved path. Tests name roots and paths as a request would.
 */
internal class TestFileBrowser(
    tempDir: Path,
    val resolver: FileBrowserPathResolver,
    secretAccess: SecretFileAccessCoordinator = SecretFileAccessCoordinator(),
    limits: FileBrowserLimits = FileBrowserLimits.DEFAULT,
    chunkUploads: FileBrowserChunkUploadManager =
        FileBrowserChunkUploadManager(Files.createTempDirectory(tempDir, "file-browser-uploads"), limits),
    serverhostDirectory: Path = Files.createTempDirectory(tempDir, "file-browser-deployments"),
) {

    private val listing = FileBrowserListing()
    private val transfers = FileBrowserTransfers(secretAccess, chunkUploads, limits)
    private val operations = FileBrowserPathOperations(secretAccess)
    private val archives = FileBrowserArchives(secretAccess, limits)
    private val serverDirectories = FileBrowserServerDirectories(
        resolver,
        noopDeployments(serverhostDirectory),
        testServerDirectories(serverhostDirectory),
    )

    /** The ID of the only root. */
    val rootId: String
        get() = resolver.publicRoots.single().id

    fun list(rootId: String, path: String?, depth: Int? = null): FileBrowserListResponse =
        listing.list(resolver.resolve(rootId, path), depth)

    fun listTree(
        rootId: String,
        path: String?,
        limit: Int? = null,
        cursor: String? = null,
        snapshotId: String? = null,
    ): FileBrowserListResponse = listing.listTree(resolver.resolve(rootId, path), limit, cursor, snapshotId)

    fun readText(rootId: String, path: String): FileBrowserTextResponse =
        transfers.readText(resolver.resolve(rootId, path))

    fun openDownload(rootId: String, path: String): FileDownload =
        transfers.openDownload(resolver.resolve(rootId, path))

    suspend fun write(rootId: String, path: String, channel: ByteReadChannel) {
        transfers.write(resolver.resolve(rootId, path), channel)
    }

    suspend fun writeChunk(
        rootId: String,
        path: String,
        uploadId: String,
        offset: Long,
        totalBytes: Long,
        channel: ByteReadChannel,
    ): ChunkUploadResponse = transfers.writeChunk(resolver.resolve(rootId, path), uploadId, offset, totalBytes, channel)

    fun createDirectory(rootId: String, path: String) {
        operations.createDirectory(resolver.resolve(rootId, path, expectedDirectory = true))
    }

    fun delete(rootId: String, path: String) {
        operations.delete(resolver.resolve(rootId, path))
    }

    fun move(rootId: String, sourcePath: String, destinationPath: String): FileBrowserEntry {
        val source = resolver.resolve(rootId, sourcePath)
        val destination = resolver.resolveMoveDestination(rootId, destinationPath, source)
        return operations.move(source, destination)
    }

    fun compress(rootId: String, sourcePath: String, destinationPath: String, replace: Boolean): FileBrowserEntry =
        archives.compress(resolver.resolve(rootId, sourcePath), resolver.resolve(rootId, destinationPath), replace)

    fun decompress(rootId: String, sourcePath: String, destinationPath: String, replace: Boolean): FileBrowserEntry {
        val source = resolver.resolve(rootId, sourcePath)
        val destination = resolver.resolve(rootId, destinationPath, expectedDirectory = true)
        return archives.decompress(source, destination, replace)
    }

    fun persistentServerDirectory(name: String): FileBrowserDirectoryResponse =
        serverDirectories.findPersistentServerDirectory(name)

    companion object {
        fun forRoot(
            tempDir: Path,
            root: Path,
            secretAccess: SecretFileAccessCoordinator = SecretFileAccessCoordinator(),
        ) = TestFileBrowser(tempDir, FileBrowserPathResolver(listOf(root)), secretAccess)

        /** Deployments without servers whose server directories are below [serverhostDirectory]`/running`. */
        fun noopDeployments(serverhostDirectory: Path): ServerDeployments {
            val host = FakeProcessHost()
            return ServerDeployments(
                testDeploymentContext(serverhostDirectory),
                configuredType = DeploymentType.LOCAL,
                hosts = mapOf(DeploymentType.LOCAL to host),
            )
        }
    }
}

/** Both steps of resolving a request path, as the HTTP edge takes them, without the permission check between them. */
internal fun FileBrowserPathResolver.resolve(
    rootId: String,
    requestedPath: String?,
    expectedDirectory: Boolean? = null,
): FileBrowserPath {
    val path = locate(rootId, requestedPath)
    rejectProtected(path, expectedDirectory)
    return path
}

/** Both steps of resolving the destination of moving [source], like [resolve]. */
internal fun FileBrowserPathResolver.resolveMoveDestination(
    rootId: String,
    requestedPath: String?,
    source: FileBrowserPath,
): FileBrowserPath {
    val destination = locate(rootId, requestedPath)
    rejectProtectedMoveDestination(destination, source)
    return destination
}

/** The names of the entries in the zip archive at [path], in the archive's order; a directory's name ends with `/`. */
internal fun listZipEntryNames(path: Path): List<String> {
    val zipFile = ZipFile.builder().setPath(path).get()
    return zipFile.use { zip ->
        val entries = zip.entries.toList()
        entries.map { entry -> entry.name }
    }
}
