package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntry
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileManifestManager
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Creates directories, and deletes and moves files and directories for the file browser. It keeps the secret
 * manifests in step: a deleted file leaves its manifest, and a moved one takes its records along.
 */
internal class FileBrowserPathOperations(
    secretFileAccessCoordinator: SecretFileAccessCoordinator,
) {

    private val secretLocks = FileBrowserSecretLocks(secretFileAccessCoordinator)
    private val manifests = SecretFileManifestManager(secretFileAccessCoordinator)

    fun createDirectory(directory: FileBrowserPath) {
        if (directory.isRequestedRoot) {
            throw RestApiRequestException("Cannot create root directory", HttpStatusCode.BadRequest)
        }
        secretLocks.write(directory.absolute) {
            directory.absolute.createDirectories()
        }
    }

    fun delete(target: FileBrowserPath) {
        if (target.isRequestedRoot) {
            throw RestApiRequestException("Cannot delete root", HttpStatusCode.BadRequest)
        }
        if (!target.absolute.exists(LinkOption.NOFOLLOW_LINKS)) {
            throw RestApiRequestException("Path not found", HttpStatusCode.NotFound)
        }
        secretLocks.write(target.absolute) {
            when {
                target.absolute.isDirectory(LinkOption.NOFOLLOW_LINKS) -> deleteDirectory(target)
                else -> Files.delete(target.absolute)
            }
            manifests.remove(target.absolute)
        }
    }

    /**
     * Moves [source] to [destination], which must not exist yet. [destination] must have passed
     * [FileBrowserPathResolver.rejectProtectedMoveDestination], so that ignore rules for directories apply to a moved
     * directory.
     */
    fun move(source: FileBrowserPath, destination: FileBrowserPath): FileBrowserEntry {
        val sourceIsDirectory = source.absolute.isDirectory(LinkOption.NOFOLLOW_LINKS)
        if (source.isRequestedRoot) {
            throw RestApiRequestException("Cannot move root", HttpStatusCode.BadRequest)
        }
        if (!source.absolute.exists(LinkOption.NOFOLLOW_LINKS)) {
            throw RestApiRequestException("Source path not found", HttpStatusCode.NotFound)
        }
        if (destination.absolute.exists(LinkOption.NOFOLLOW_LINKS)) {
            throw RestApiRequestException("Destination already exists", HttpStatusCode.Conflict)
        }
        if (sourceIsDirectory && destination.absolute.startsWith(source.absolute)) {
            throw RestApiRequestException("Cannot move a directory into itself", HttpStatusCode.BadRequest)
        }
        if (sourceIsDirectory) {
            source.root.rejectProtectedDescendants(source.absolute)
        }
        val parent = destination.absolute.parent
            ?: throw RestApiRequestException("Destination has no parent", HttpStatusCode.BadRequest)
        requireDirectory(parent)
        secretLocks.write(source.absolute, destination.absolute) {
            moveWithManifestRecords(source.absolute, destination.absolute)
        }
        return readEntry(destination.absolute, destination.relativeToRequestedRoot())
    }

    private fun deleteDirectory(directory: FileBrowserPath) {
        directory.root.rejectProtectedDescendants(directory.absolute)
        deleteRecursively(directory.absolute)
    }

    // Runs under the secret write locks of source and destination.
    private fun moveWithManifestRecords(source: Path, destination: Path) {
        val recordsStaged = stageManifestRecords(source, destination)
        try {
            // Without options, Files.move refuses a destination that exists when the move starts. An atomic move would
            // not: a rename replaces an existing file or empty directory, and only the check in [move], outside the
            // lock, would stand in its way. Within one file system Files.move renames, which is atomic too. Across file
            // systems it copies a file or an empty directory, and fails for a directory with contents.
            Files.move(source, destination)
        } catch (error: IOException) {
            if (recordsStaged) {
                removeStagedManifestRecords(destination, error)
            }
            throw error
        }
        when {
            recordsStaged -> manifests.remove(source)
            else -> manifests.markForInspection(destination)
        }
    }

    // Copies the manifest records of source to destination; true if there were any.
    private fun stageManifestRecords(source: Path, destination: Path): Boolean {
        return try {
            manifests.stageMove(source, destination)
        } catch (error: IllegalArgumentException) {
            throw RestApiRequestException(
                error.message ?: "Secret-managed move is not safe",
                HttpStatusCode.Conflict,
                error,
            )
        }
    }

    @Suppress("TooGenericExceptionCaught") // the failed move is what to report; any cleanup error is attached to it
    private fun removeStagedManifestRecords(destination: Path, moveError: IOException) {
        try {
            manifests.remove(destination)
        } catch (cleanupError: Exception) {
            moveError.addSuppressed(cleanupError)
        }
    }
}
