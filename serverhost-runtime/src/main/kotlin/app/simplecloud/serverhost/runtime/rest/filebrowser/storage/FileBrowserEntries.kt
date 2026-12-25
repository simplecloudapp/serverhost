package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntry
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserEntryType
import io.ktor.http.HttpStatusCode
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/** The entry for [path] as responses show it, named [displayedPath]. */
internal fun readEntry(path: Path, displayedPath: String): FileBrowserEntry {
    val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    return toEntry(path, displayedPath, attributes)
}

internal fun toEntry(path: Path, displayedPath: String, attributes: BasicFileAttributes): FileBrowserEntry {
    val type = when {
        attributes.isDirectory -> FileBrowserEntryType.DIRECTORY
        else -> FileBrowserEntryType.FILE
    }
    val size = when (type) {
        FileBrowserEntryType.FILE -> attributes.size()
        FileBrowserEntryType.DIRECTORY -> null
    }
    val modifiedAt = Instant.ofEpochMilli(attributes.lastModifiedTime().toMillis()).toString()
    return FileBrowserEntry(
        name = path.name,
        path = displayedPath,
        type = type,
        size = size,
        modifiedAt = modifiedAt,
    )
}

internal fun requireDirectory(path: Path) {
    if (!path.exists(LinkOption.NOFOLLOW_LINKS)) {
        throw RestApiRequestException("Directory not found", HttpStatusCode.NotFound)
    }
    if (!path.isDirectory(LinkOption.NOFOLLOW_LINKS)) {
        throw RestApiRequestException("Path is not a directory", HttpStatusCode.BadRequest)
    }
}

internal fun requireRegularFileOrDirectory(path: Path) {
    if (!path.exists(LinkOption.NOFOLLOW_LINKS)) {
        throw RestApiRequestException("Path not found", HttpStatusCode.NotFound)
    }
    val isFileOrDirectory =
        path.isRegularFile(LinkOption.NOFOLLOW_LINKS) || path.isDirectory(LinkOption.NOFOLLOW_LINKS)
    if (!isFileOrDirectory) {
        throw RestApiRequestException("Path is not a file or directory", HttpStatusCode.BadRequest)
    }
}

internal fun requireRegularFile(path: Path) {
    if (!path.exists(LinkOption.NOFOLLOW_LINKS)) {
        throw RestApiRequestException("File not found", HttpStatusCode.NotFound)
    }
    if (!path.isRegularFile(LinkOption.NOFOLLOW_LINKS)) {
        throw RestApiRequestException("Path is not a file", HttpStatusCode.BadRequest)
    }
}

/** Refuses to write a file at [file] when it names the request's root or an existing directory. */
internal fun rejectUnwritableFileTarget(file: FileBrowserPath) {
    if (file.isRequestedRoot) {
        throw RestApiRequestException("Cannot write to root", HttpStatusCode.BadRequest)
    }
    if (Files.isDirectory(file.absolute, LinkOption.NOFOLLOW_LINKS)) {
        throw RestApiRequestException("Path is a directory", HttpStatusCode.BadRequest)
    }
}
