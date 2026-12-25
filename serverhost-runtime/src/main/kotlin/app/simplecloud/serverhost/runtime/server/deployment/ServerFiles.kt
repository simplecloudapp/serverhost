package app.simplecloud.serverhost.runtime.server.deployment

import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.listDirectoryEntries

/**
 * Puts the files a server starts from into its server directory, and deletes them after it stopped. The server
 * directory belongs to the server code; hosts run the program in it as it is.
 */
internal object ServerFiles {

    private val logger = LogManager.getLogger(ServerFiles::class.java)

    /**
     * The name [serverFile] gets in [serverDirectory], or `null` if it lies there itself under that name (a blueprint
     * pointing into the server directory), so it isn't placed. Compares the real paths of the files on the disk.
     */
    fun nameToPlaceUnlessAlreadyThere(serverFile: CachedServerFile, serverDirectory: Path): String? {
        val target = serverDirectory.resolve(serverFile.fileName)
        return when {
            isSameLocation(serverFile.path, target) -> null
            else -> serverFile.fileName
        }
    }

    /**
     * Puts [serverFile] into [serverDirectory] under its [CachedServerFile.fileName], the way its
     * [CachedServerFile.placement] says, replacing a file of that name. Only for a file that
     * [nameToPlaceUnlessAlreadyThere] gave a name for.
     *
     * A link to [serverFile] left there by an earlier start is replaced too, so it counts as placed by this start and
     * is deleted after it.
     */
    fun placeServerFile(serverFile: CachedServerFile, serverDirectory: Path) {
        place(serverFile.path, serverDirectory.resolve(serverFile.fileName), serverFile.placement)
    }

    /**
     * Puts [serverFile]'s [CachedServerFile.libraries] into [serverDirectory], replacing files of their names.
     */
    fun placeLibraries(serverFile: CachedServerFile, serverDirectory: Path) {
        for ((name, source) in serverFile.libraries) {
            place(source, serverDirectory.resolve(name), CachedServerFile.Placement.forFile(name))
        }
    }

    /**
     * Copies [source] to [target], replacing it, and makes the copy executable.
     */
    fun copyExecutable(source: Path, target: Path) {
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
        val file = target.toFile()
        val executable = file.canExecute() || (file.setExecutable(true, false) && file.canExecute())
        check(executable) { "Failed to make $target executable" }
    }

    /**
     * Deletes the [fileNames] that were placed into [serverDirectory], and the folders they leave empty there. Files
     * that can't be deleted are logged.
     */
    @Suppress("TooGenericExceptionCaught") // a file that can't be deleted must not keep the others from being deleted
    fun deletePlacedFiles(serverDirectory: Path, fileNames: List<String>) {
        fileNames.forEach { fileName ->
            try {
                val file = serverDirectory.resolve(fileName)
                Files.deleteIfExists(file)
                deleteEmptyFolders(file.parent, serverDirectory)
            } catch (exception: Exception) {
                logger.warn("Failed to remove $fileName from $serverDirectory", exception)
            }
        }
    }

    // Deletes [folder] and the folders around it, up to [serverDirectory], as long as they are empty.
    private tailrec fun deleteEmptyFolders(folder: Path, serverDirectory: Path) {
        if (folder == serverDirectory || !isEmptyFolder(folder)) return
        Files.delete(folder)
        deleteEmptyFolders(folder.parent, serverDirectory)
    }

    // A link to a folder is the user's own, so it isn't taken for one.
    private fun isEmptyFolder(path: Path): Boolean {
        val isFolder = Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
        return isFolder && path.listDirectoryEntries().isEmpty()
    }

    private fun place(source: Path, target: Path, placement: CachedServerFile.Placement) {
        Files.createDirectories(target.parent)
        deleteReplacedFileAndWarnIfForeign(source, target)
        when (placement) {
            CachedServerFile.Placement.LINK_OR_COPY -> linkOrCopy(source, target)
            CachedServerFile.Placement.COPY -> Files.copy(source, target)
            CachedServerFile.Placement.COPY_EXECUTABLE -> copyExecutable(source, target)
        }
    }

    // Linking from another file system fails with an unchecked exception, not an IOException, so any failure copies.
    private fun linkOrCopy(source: Path, target: Path) {
        try {
            Files.createLink(target, source)
        } catch (ignored: Exception) {
            Files.copy(source, target)
        }
    }

    // Deletes the file that [source] is about to replace at [target]. Unless it has the content of [source] (a link
    // left by an earlier start, or a copy from a template), it may be the user's own file, so its replacement is
    // logged.
    private fun deleteReplacedFileAndWarnIfForeign(source: Path, target: Path) {
        val isOtherFile = Files.exists(target) && !hasSameContent(source, target)
        if (isOtherFile) {
            logger.warn("Replacing $target with the server file $source; the other file of that name is deleted")
        }
        Files.deleteIfExists(target)
    }

    // Whether [target] is [source] itself, e.g. a blueprint pointing into the server directory, rather than a link to
    // it. A missing target is never the source.
    private fun isSameLocation(source: Path, target: Path): Boolean {
        if (!Files.exists(target)) return false
        val sourceLocation = source.toRealPath()
        val targetLocation = target.toRealPath()
        return sourceLocation == targetLocation
    }
}

/** What [Files.mismatch] returns for files with the same content. */
private const val SAME_CONTENT = -1L

// A [target] that can't be read counts as different, so it is still replaced, with a warning.
private fun hasSameContent(source: Path, target: Path): Boolean = try {
    Files.mismatch(source, target) == SAME_CONTENT
} catch (ignored: IOException) {
    false
}

private const val PLACED_FILES = "placed-files"

/**
 * Records the files placed into the server directory in a deployment cache entry, so they are removed after a
 * recovery too.
 */
internal fun ConfigurationNode.writePlacedFiles(fileNames: List<String>) {
    node(PLACED_FILES).setList(String::class.java, fileNames)
}

/**
 * Reads the files placed into the server directory; none in entries written by earlier versions.
 */
internal fun ConfigurationNode.readPlacedFiles(): List<String> {
    return node(PLACED_FILES).getList(String::class.java).orEmpty()
}
