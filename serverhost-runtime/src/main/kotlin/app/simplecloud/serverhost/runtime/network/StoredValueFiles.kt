package app.simplecloud.serverhost.runtime.network

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Reads the trimmed text of [path], or null if the file doesn't exist or is blank. Any other failure to read it, such
 * as a folder on the way that this serverhost may not search, fails with an [UnreadableStoredValueException], so that
 * an unreadable file is never taken for a missing one. The file is read without checking first whether it exists,
 * because that check is false for such a folder too.
 */
internal fun readStoredValue(path: Path): String? {
    val text = try {
        path.readText()
    } catch (_: NoSuchFileException) {
        null
    } catch (exception: IOException) {
        throw UnreadableStoredValueException(path, exception)
    }
    val value = text?.trim()
    return when {
        value.isNullOrEmpty() -> null
        else -> value
    }
}

/** The file of a stored value can't be read. The message names the file and the reason, for the log. */
internal class UnreadableStoredValueException(path: Path, cause: IOException) :
    IOException("The file $path can't be read by this serverhost: ${describeReadFailure(cause)}", cause)

// The message of a FileSystemException starts with the file's path, which the message above names already; an
// AccessDeniedException has nothing else.
private fun describeReadFailure(exception: IOException): String = when (exception) {
    is AccessDeniedException -> "permission denied"
    is FileSystemException -> exception.reason ?: exception.javaClass.simpleName
    else -> exception.message ?: exception.javaClass.simpleName
}
