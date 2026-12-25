package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntry
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileManifestManager
import app.simplecloud.serverhost.shared.archive.ArchiveType
import app.simplecloud.serverhost.shared.files.replaceAtomically
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Compresses files and directories into archives and extracts archives for the file browser. An archive is written
 * next to its destination and moved there when complete. An extraction reads the whole archive into a staging
 * directory first and moves the entries into place only when every entry was read, so a refused or broken archive
 * changes nothing.
 */
internal class FileBrowserArchives(
    secretFileAccessCoordinator: SecretFileAccessCoordinator,
    private val limits: FileBrowserLimits,
) {

    private val secretLocks = FileBrowserSecretLocks(secretFileAccessCoordinator)
    private val manifests = SecretFileManifestManager(secretFileAccessCoordinator)
    private val extractor = ArchiveExtractor(limits)
    private val placer = ExtractedEntryPlacer(manifests)

    fun compress(source: FileBrowserPath, destination: FileBrowserPath, replace: Boolean): FileBrowserEntry {
        val type = ArchiveType.fromFileName(destination.absolute)
            ?: throw RestApiRequestException("Unsupported archive format", HttpStatusCode.BadRequest)
        requireRegularFileOrDirectory(source.absolute)
        rejectUnwritableFileTarget(destination)
        if (destination.absolute.exists(LinkOption.NOFOLLOW_LINKS) && !replace) {
            throw RestApiRequestException("Destination already exists", HttpStatusCode.Conflict)
        }
        if (destination.absolute.startsWith(source.absolute)) {
            throw RestApiRequestException(
                "Cannot write the archive into the path it compresses",
                HttpStatusCode.BadRequest,
            )
        }
        writeArchiveUnderSecretLock(source, destination, type)
        return readEntry(destination.absolute, destination.relativeToRequestedRoot())
    }

    // The archive's content picks the format; a name that says another one only gets a warning.
    fun decompress(source: FileBrowserPath, destination: FileBrowserPath, replace: Boolean): FileBrowserEntry {
        requireRegularFile(source.absolute)
        val type = detectArchiveType(source)
            ?: throw RestApiRequestException("Unsupported archive format", HttpStatusCode.BadRequest)
        rejectExtractionDestination(source, destination)
        extractUnderSecretLock(source.absolute, type, destination, replace)
        return readEntry(destination.absolute, destination.relativeToRequestedRoot())
    }

    // Reading the start of the archive can fail like extracting it, also by needing too much memory.
    private fun detectArchiveType(source: FileBrowserPath): ArchiveType? = try {
        ArchiveType.detectForExtraction(source.absolute, limits.archiveMemoryLimitKiB)
    } catch (error: IOException) {
        throw translateArchiveError(error, "decompress", source)
    }

    private fun rejectExtractionDestination(source: FileBrowserPath, destination: FileBrowserPath) {
        if (destination.isRequestedRoot) {
            throw RestApiRequestException("Cannot extract to root", HttpStatusCode.BadRequest)
        }
        if (
            destination.absolute.exists(LinkOption.NOFOLLOW_LINKS) &&
            !destination.absolute.isDirectory(LinkOption.NOFOLLOW_LINKS)
        ) {
            throw RestApiRequestException("Destination is not a directory", HttpStatusCode.BadRequest)
        }
        if (source.absolute.startsWith(destination.absolute)) {
            throw RestApiRequestException(
                "Cannot extract archive into one of its own parent directories",
                HttpStatusCode.BadRequest,
            )
        }
    }

    private fun writeArchiveUnderSecretLock(
        source: FileBrowserPath,
        destination: FileBrowserPath,
        type: ArchiveType,
    ) {
        try {
            secretLocks.write(source.absolute, destination.absolute) {
                rejectArchivingProtectedFiles(source)
                writeStagedArchive(source.absolute, destination.absolute, type)
            }
        } catch (error: IOException) {
            throw translateArchiveError(error, "compress", destination)
        } catch (error: IllegalArgumentException) {
            throw translateArchiveError(error, "compress", destination)
        }
    }

    // Runs under the secret write lock of source. A server folder with materialized secrets keeps their manifest in its
    // `.simplecloud` folder, which is reserved, so rejectProtectedDescendants refuses that server folder and every
    // folder above it, such as its group folder. That is the guard against a raw archive of a whole server folder's
    // secrets; containsManagedDescendant covers only the files and folders inside a server folder.
    private fun rejectArchivingProtectedFiles(source: FileBrowserPath) {
        source.root.rejectProtectedDescendants(source.absolute)
        if (manifests.containsManagedDescendant(source.absolute)) {
            throw RestApiRequestException(
                "Secret-managed files cannot be exported as a raw archive",
                HttpStatusCode.Conflict,
            )
        }
    }

    private fun writeStagedArchive(source: Path, destination: Path, type: ArchiveType) {
        val stagingDirectory = nearestExistingDirectory(destination.parent)
        val stagedArchive = FileBrowserStaging.removeLeftoversAndCreateFile(
            directory = stagingDirectory,
            kind = StagingFileKind.COMPRESS,
        )
        try {
            // A file is archived under its own name, a directory as its content.
            ArchiveEntrySink.create(stagedArchive, type).use { sink ->
                when {
                    source.isDirectory(LinkOption.NOFOLLOW_LINKS) -> addDirectory(source, source, sink)
                    else -> sink.putFile(source, source.fileName.toString())
                }
            }
            destination.parent.createDirectories()
            replaceAtomically(stagedArchive, destination)
        } finally {
            Files.deleteIfExists(stagedArchive)
        }
    }

    // Adds the files below directory, and the empty directories, with names relative to root.
    private fun addDirectory(root: Path, directory: Path, sink: ArchiveEntrySink) {
        val children = listArchiveChildren(directory)
        val isEmptySubdirectory = children.isEmpty() && directory != root
        if (isEmptySubdirectory) {
            sink.putEmptyDirectory(directory, formatRelativePath(root, directory))
        }
        for (child in children) {
            when {
                child.isDirectory(LinkOption.NOFOLLOW_LINKS) -> addDirectory(root, child, sink)
                else -> sink.putFile(child, formatRelativePath(root, child))
            }
        }
    }

    // Skips symbolic links: one created after rejectProtectedDescendants checked the directory must not be followed.
    // Skips staging leftovers too, which aren't part of the directory's content.
    private fun listArchiveChildren(directory: Path): List<Path> {
        return Files.list(directory).use { children ->
            children.filter(::belongsInArchive).toList()
        }
    }

    private fun extractUnderSecretLock(
        archive: Path,
        type: ArchiveType,
        destination: FileBrowserPath,
        replace: Boolean,
    ) {
        try {
            secretLocks.write(archive, destination.absolute) {
                extractThroughStaging(archive, type, destination, replace)
                manifests.requestDiscovery(destination.absolute)
            }
        } catch (error: IOException) {
            throw translateArchiveError(error, "decompress", destination)
        } catch (error: IllegalArgumentException) {
            throw translateArchiveError(error, "decompress", destination)
        }
    }

    // The staging directory is inside the destination if it exists, otherwise in its nearest existing parent, so the
    // entries move within one file system, also when the destination is a mount point: a folder that isn't empty
    // can't be moved across file systems.
    private fun extractThroughStaging(
        archive: Path,
        type: ArchiveType,
        destination: FileBrowserPath,
        replace: Boolean,
    ) {
        val stagingParent = nearestExistingDirectory(destination.absolute)
        val staging = FileBrowserStaging.removeLeftoversAndCreateDirectory(stagingParent)
        try {
            extractor.extract(archive, type, destination, staging)
            placer.place(staging, destination.absolute, replace)
        } finally {
            deleteRecursively(staging)
        }
    }
}

private fun belongsInArchive(child: Path): Boolean {
    val isStagingEntry = FileBrowserStaging.isStagingName(child.fileName.toString())
    return !Files.isSymbolicLink(child) && !isStagingEntry
}
