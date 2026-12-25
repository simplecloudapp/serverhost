package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * [path] relative to [base], with `/` between the names. A name is kept as it is, so a `\` in a file name on Linux
 * stays part of that name instead of becoming a separator.
 */
internal fun formatRelativePath(base: Path, path: Path): String {
    return base.relativize(path).joinToString("/")
}

/** The closest of [path] and its parents that exists; a file staged there can be moved to [path] on one file system. */
internal fun nearestExistingDirectory(path: Path): Path {
    return generateSequence(path) { current -> current.parent }
        .first { current -> Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS) }
}

/** Lets a tree walk go on past an entry that was deleted while it ran, and fails it for any other error. */
internal fun continueIfVanished(error: IOException): FileVisitResult {
    return when (error) {
        is NoSuchFileException -> FileVisitResult.CONTINUE
        else -> throw error
    }
}

/** Deletes [path] and, if it is a directory, everything below it. Entries that are already gone are skipped. */
internal fun deleteRecursively(path: Path) {
    Files.walkFileTree(
        path,
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
                return continueIfVanished(error)
            }

            override fun postVisitDirectory(directory: Path, error: IOException?): FileVisitResult {
                if (error != null) {
                    continueIfVanished(error)
                }
                Files.deleteIfExists(directory)
                return FileVisitResult.CONTINUE
            }
        },
    )
}
