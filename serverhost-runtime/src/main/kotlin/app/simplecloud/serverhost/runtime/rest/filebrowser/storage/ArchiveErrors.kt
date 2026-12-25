package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import io.ktor.http.HttpStatusCode
import org.apache.commons.compress.MemoryLimitException
import org.apache.commons.compress.PasswordRequiredException
import java.nio.file.AccessDeniedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Path

/**
 * The response for an archive [operation] that failed with [error]. A file system error names its path relative to
 * the root the request named, so that the response doesn't show where the serverhost keeps its files.
 */
internal fun translateArchiveError(
    error: Exception,
    operation: String,
    request: FileBrowserPath,
): RestApiRequestException {
    val exceededMemoryLimit = generateSequence<Throwable>(error) { current -> current.cause }
        .any { current -> current is MemoryLimitException }
    val message = when {
        exceededMemoryLimit -> "Archive requires too much memory to $operation"
        error is PasswordRequiredException -> "Archive is encrypted"
        error is FileSystemException -> "Could not $operation archive: ${describeFileSystemError(error, request)}"
        else -> "Could not $operation archive: ${error.message}"
    }
    val status = when {
        exceededMemoryLimit -> HttpStatusCode.PayloadTooLarge
        else -> HttpStatusCode.BadRequest
    }
    return RestApiRequestException(message, status, error)
}

// The reason, after the path when it is below the request's root. For a failed move that is the target, the path the
// user knows; the source may be in a staging directory.
private fun describeFileSystemError(error: FileSystemException, request: FileBrowserPath): String {
    val reason = error.reason ?: fileSystemErrorReason(error)
    val failedFile = error.otherFile ?: error.file
    val failedPath = when (failedFile) {
        null -> null
        else -> Path.of(failedFile).normalize()
    }
    val isBelowRequestedRoot = failedPath != null &&
        failedPath.isAbsolute &&
        failedPath.startsWith(request.requestedRootDirectory) &&
        failedPath != request.requestedRootDirectory
    return when {
        isBelowRequestedRoot -> "${request.relativeToRequestedRoot(failedPath)}: $reason"
        else -> reason
    }
}

private fun fileSystemErrorReason(error: FileSystemException): String {
    return when (error) {
        is AccessDeniedException -> "Permission denied"
        is NoSuchFileException -> "No such file or directory"
        is FileAlreadyExistsException -> "File already exists"
        is NotDirectoryException -> "Not a directory"
        is DirectoryNotEmptyException -> "Directory not empty"
        else -> "File system error"
    }
}
