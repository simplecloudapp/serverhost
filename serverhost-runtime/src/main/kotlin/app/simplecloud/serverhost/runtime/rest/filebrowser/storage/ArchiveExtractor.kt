package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRulesCache
import app.simplecloud.serverhost.shared.archive.ArchiveType
import io.ktor.http.HttpStatusCode
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.outputStream

/**
 * Reads every entry of an archive into a staging directory. Each entry must have a place in the destination that the
 * file browser would write to, and the archive must stay within the [limits]; otherwise the whole archive is refused.
 */
internal class ArchiveExtractor(
    private val limits: FileBrowserLimits,
) {

    /** Extracts [archive], an archive of [type], into [staging], whose content is meant to end up in [destination]. */
    fun extract(archive: Path, type: ArchiveType, destination: FileBrowserPath, staging: Path) {
        val target = ExtractionTarget(destination, staging, FileBrowserIgnoreRulesCache())
        val extractedBytes = AtomicLong()
        ArchiveEntrySource.open(archive, type, limits.archiveMemoryLimitKiB).use { source ->
            val entries = generateSequence { source.nextEntry() }
            for ((index, entry) in entries.withIndex()) {
                if (index >= limits.maxArchiveEntries) {
                    throw RestApiRequestException("Archive contains too many entries", HttpStatusCode.PayloadTooLarge)
                }
                when (entry.kind) {
                    ArchiveEntrySource.EntryKind.DELETION -> Unit
                    ArchiveEntrySource.EntryKind.DIRECTORY -> extractDirectory(entry, target)
                    ArchiveEntrySource.EntryKind.FILE -> extractFile(source, entry, target, extractedBytes)
                }
            }
        }
    }

    private fun extractDirectory(entry: ArchiveEntrySource.Entry, target: ExtractionTarget) {
        val stagedDirectory = resolveStagedEntry(entry.name, isDirectory = true, target)
        createExtractDirectories(stagedDirectory)
    }

    private fun extractFile(
        source: ArchiveEntrySource,
        entry: ArchiveEntrySource.Entry,
        target: ExtractionTarget,
        extractedBytes: AtomicLong,
    ) {
        rejectExtractedBytes(extractedBytes.get() + maxOf(entry.size, 0L))
        val stagedFile = resolveStagedEntry(entry.name, isDirectory = false, target)
        createExtractDirectories(stagedFile.parent)
        if (stagedFile.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
            throw RestApiRequestException("Archive entry conflicts with a directory", HttpStatusCode.Conflict)
        }
        stagedFile.outputStream().use { output ->
            copyEntryData(source, output, extractedBytes)
        }
    }

    // Where the entry named entryName goes in the staging directory. Its place in the destination must be one the file
    // browser would write to.
    private fun resolveStagedEntry(entryName: String, isDirectory: Boolean, target: ExtractionTarget): Path {
        val destination = target.destination
        val destinationPath = resolveArchiveEntry(destination.absolute, entryName)
        destination.root.rejectUnsafePath(destinationPath)
        if (destination.root.isIgnored(destinationPath, isDirectory, target.ignoreRules)) {
            throw RestApiRequestException("Path is ignored", HttpStatusCode.Forbidden)
        }
        return target.staging.resolve(destination.absolute.relativize(destinationPath))
    }

    private fun resolveArchiveEntry(destination: Path, rawName: String): Path {
        val entryName = rawName.replace('\\', '/').trimStart('/')
        val components = entryName.split('/')
        val hasForbiddenComponent = components.any { component ->
            component == ".." || ConfiguredFileBrowserRoot.isReservedComponent(component)
        }
        if (entryName.isBlank() || hasForbiddenComponent) {
            throw RestApiRequestException("Archive entry path is not allowed", HttpStatusCode.BadRequest)
        }
        val entryPath = destination.resolve(entryName).normalize()
        if (!entryPath.startsWith(destination)) {
            throw RestApiRequestException("Archive entry escapes destination", HttpStatusCode.Forbidden)
        }
        return entryPath
    }

    private fun createExtractDirectories(directory: Path) {
        val nearestExisting = generateSequence(directory) { current -> current.parent }
            .first { current -> current.exists(LinkOption.NOFOLLOW_LINKS) }
        if (!nearestExisting.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
            throw RestApiRequestException("Archive entry conflicts with a file", HttpStatusCode.Conflict)
        }
        try {
            directory.createDirectories()
        } catch (error: FileAlreadyExistsException) {
            throw RestApiRequestException("Archive entry conflicts with a file", HttpStatusCode.Conflict, error)
        }
    }

    private fun copyEntryData(source: ArchiveEntrySource, output: OutputStream, extractedBytes: AtomicLong) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        do {
            val read = source.read(buffer)
            val endOfEntry = read == -1
            if (!endOfEntry) {
                rejectExtractedBytes(extractedBytes.addAndGet(read.toLong()))
                output.write(buffer, 0, read)
            }
        } while (!endOfEntry)
    }

    private fun rejectExtractedBytes(bytes: Long) {
        if (bytes > limits.maxArchiveExtractBytes) {
            throw RestApiRequestException("Archive is too large to extract", HttpStatusCode.PayloadTooLarge)
        }
    }

    /** Where the entries go: their place in [destination], first written to [staging]. */
    private class ExtractionTarget(
        val destination: FileBrowserPath,
        val staging: Path,
        val ignoreRules: FileBrowserIgnoreRulesCache,
    )
}
