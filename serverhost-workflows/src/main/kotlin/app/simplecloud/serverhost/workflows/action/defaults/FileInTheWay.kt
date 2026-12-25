package app.simplecloud.serverhost.workflows.action.defaults

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * The existing file, not a directory, at [directory] or at one of its parents, or null if there is none. With
 * `replace: false`, a copy, an extraction or a compression keeps such a file, so it can't create [directory].
 */
internal fun findFileInTheWay(directory: Path): Path? {
    val directoryAndParents = generateSequence(directory) { path -> path.parent }
    return directoryAndParents.firstOrNull(::isExistingFile)
}

private fun isExistingFile(path: Path): Boolean = path.exists() && !path.isDirectory()
