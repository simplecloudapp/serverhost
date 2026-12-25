package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.util.SecretPlaceholderDetector
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

/**
 * Copies one file for [CopyAction], looking for secret placeholders in the same pass if asked to. It exists so that
 * [CopyAction] holds the walk over the source and this the copy of each file.
 */
internal object FileCopy {
    private val logger = LogManager.getLogger(FileCopy::class.java)

    /**
     * Copies a single file. A symbolic link is copied like [Files.copy] does: a link to a file as a copy of that file,
     * a link to a directory as an empty directory, and a broken link fails. Only regular files are indexed.
     *
     * @param source The source file
     * @param targetPath Where the copy goes
     * @param replace Whether an existing file at [targetPath] is replaced; if not, it is kept, and so is a directory
     * there, with a warning
     * @param indexSecretPlaceholders Whether to look for secret placeholders while copying
     * @return the normalized destination when a secret expression was found, otherwise `null`
     */
    fun copy(source: Path, targetPath: Path, replace: Boolean, indexSecretPlaceholders: Boolean): Path? {
        return when {
            !replace && targetPath.isDirectory() -> {
                logger.warn("Kept the existing directory {}/; the file {} wasn't copied", targetPath, source)
                null
            }

            !replace && targetPath.exists() -> {
                logger.debug("Keeping existing '{}' (replace=false)", targetPath)
                null
            }

            indexSecretPlaceholders && canHoldPlaceholder(source) -> copyAndIndex(source, targetPath, replace)

            else -> {
                copyWithoutIndexing(source, targetPath, replace)
                null
            }
        }
    }

    /**
     * Copies a single file like [copy] and creates the parent directories of [targetPath] first. With [replace] false,
     * a file where one of them would go is kept, with a warning, and nothing is copied.
     */
    fun copyCreatingParents(source: Path, targetPath: Path, replace: Boolean, indexSecretPlaceholders: Boolean): Path? {
        val targetParent = targetPath.toAbsolutePath().parent
        val fileInTheWay = when {
            replace -> null
            else -> findFileInTheWay(targetParent)
        }
        return when (fileInTheWay) {
            null -> createParentAndCopy(source, targetPath, replace, indexSecretPlaceholders)
            else -> keepFileInTheWay(fileInTheWay, source, targetPath)
        }
    }

    private fun createParentAndCopy(
        source: Path,
        targetPath: Path,
        replace: Boolean,
        indexSecretPlaceholders: Boolean,
    ): Path? {
        Files.createDirectories(targetPath.toAbsolutePath().parent)
        return copy(source, targetPath, replace, indexSecretPlaceholders)
    }

    private fun keepFileInTheWay(fileInTheWay: Path, source: Path, targetPath: Path): Path? {
        logger.warn("Kept the existing file {}; the file {} wasn't copied to {}", fileInTheWay, source, targetPath)
        return null
    }

    private fun canHoldPlaceholder(source: Path): Boolean {
        return Files.isRegularFile(source) && SecretPlaceholderDetector.shouldInspect(source)
    }

    private fun copyWithoutIndexing(source: Path, targetPath: Path, replace: Boolean) {
        when {
            replace -> Files.copy(source, targetPath, StandardCopyOption.REPLACE_EXISTING)
            else -> Files.copy(source, targetPath)
        }
    }

    /**
     * Copies a text file while looking for secret expressions in it.
     * @return the normalized destination when a secret expression was found, otherwise `null`
     */
    private fun copyAndIndex(source: Path, targetPath: Path, replace: Boolean): Path? {
        val normalizedSource = source.toAbsolutePath().normalize()
        val normalizedTarget = targetPath.toAbsolutePath().normalize()
        val containsSecretPlaceholder = when {
            normalizedSource == normalizedTarget -> SecretPlaceholderDetector.contains(source)
            else -> copyAndDetect(source, targetPath, replace)
        }
        copyPosixPermissions(source, targetPath)
        return when {
            containsSecretPlaceholder -> normalizedTarget
            else -> null
        }
    }

    private fun copyAndDetect(source: Path, targetPath: Path, replace: Boolean): Boolean {
        return Files.newInputStream(source).use { input ->
            openTarget(targetPath, replace).use { output ->
                SecretPlaceholderDetector.copyAndDetect(input, output)
            }
        }
    }

    // With [replace], what is at [target] is deleted first, as Files.copy with REPLACE_EXISTING does in
    // copyWithoutIndexing: a file, a link or an empty directory. A directory with contents fails the copy.
    private fun openTarget(target: Path, replace: Boolean): OutputStream {
        if (replace) {
            Files.deleteIfExists(target)
        }
        return Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    }

    // A copy whose permissions can't be copied, for example on a file system without POSIX permissions, keeps the
    // default ones.
    private fun copyPosixPermissions(source: Path, target: Path) {
        try {
            val permissions = Files.getPosixFilePermissions(source)
            Files.setPosixFilePermissions(target, permissions)
        } catch (error: UnsupportedOperationException) {
            logger.debug("Could not copy POSIX permissions from '{}' to '{}': {}", source, target, error.message)
        } catch (error: IOException) {
            logger.debug("Could not copy POSIX permissions from '{}' to '{}': {}", source, target, error.message)
        }
    }
}
