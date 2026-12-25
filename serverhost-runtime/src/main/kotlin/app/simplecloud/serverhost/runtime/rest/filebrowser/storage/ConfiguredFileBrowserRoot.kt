package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.SERVER_INTERNAL_DIRECTORY
import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRules
import app.simplecloud.serverhost.runtime.rest.filebrowser.ignore.FileBrowserIgnoreRulesCache
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserDirectoryResponse
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserRoot
import io.ktor.http.HttpStatusCode
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** A configured file browser root and the safety rules for the paths below it. */
internal class ConfiguredFileBrowserRoot(
    val id: String,
    val directory: Path,
) {

    fun toPublicRoot(): FileBrowserRoot {
        return FileBrowserRoot(id = id, path = directory.toString())
    }

    fun contains(path: Path): Boolean {
        return path.startsWith(directory)
    }

    fun canExposeDirectory(path: Path): Boolean {
        val isRoot = path == directory
        return isRoot || !isIgnored(path, isDirectory = true, FileBrowserIgnoreRulesCache())
    }

    /**
     * Whether [path] has a reserved name in it (`.filebrowserignore`, `.simplecloud` or a staging name, see
     * [FileBrowserStaging]), or an ignore rule matches it:
     * a rule in this root's directory or in a directory between it and [path].
     */
    fun isIgnored(path: Path, isDirectory: Boolean, ignoreRules: FileBrowserIgnoreRulesCache): Boolean {
        return containsReservedName(path) || isIgnoredByRules(path, isDirectory, ignoreRules)
    }

    fun toDirectoryResponse(path: Path): FileBrowserDirectoryResponse {
        return FileBrowserDirectoryResponse(
            root = id,
            path = formatRelativePath(path),
        )
    }

    fun formatRelativePath(path: Path): String {
        return formatRelativePath(directory, path)
    }

    /** Refuses [path] if it has a reserved name in it, or a symbolic link on the way from this root to it. */
    fun rejectUnsafePath(path: Path) {
        val reservedName = directory.relativize(path).firstOrNull { name -> isReservedComponent(name.toString()) }
        if (reservedName != null) {
            throw RestApiRequestException("$reservedName is reserved", HttpStatusCode.Forbidden)
        }
        if (containsSymbolicLink(path)) {
            throw RestApiRequestException("Symbolic links are not supported", HttpStatusCode.Forbidden)
        }
    }

    /**
     * Refuses [path] if anything below it is a symbolic link or ignored, so that deleting, moving or archiving it can't
     * reach a path the file browser refuses. [path] itself isn't checked, and a file has nothing below it. Staging
     * leftovers (see [FileBrowserStaging]) and what is in them don't count: they go with the directory when it is
     * deleted or moved, and an archive leaves them out. Entries that vanish during the check are skipped.
     */
    fun rejectProtectedDescendants(path: Path) {
        val ignoreRules = FileBrowserIgnoreRulesCache()
        Files.walkFileTree(
            path,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(entry: Path, attributes: BasicFileAttributes): FileVisitResult {
                    return when {
                        isStagingEntry(path, entry) -> FileVisitResult.SKIP_SUBTREE

                        else -> {
                            rejectProtectedDescendant(path, entry, attributes, ignoreRules)
                            FileVisitResult.CONTINUE
                        }
                    }
                }

                override fun visitFile(entry: Path, attributes: BasicFileAttributes): FileVisitResult {
                    if (!isStagingEntry(path, entry)) {
                        rejectProtectedDescendant(path, entry, attributes, ignoreRules)
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(entry: Path, error: IOException): FileVisitResult {
                    return continueIfVanished(error)
                }
            },
        )
    }

    // [checkedPath] itself never counts as one: requests can't name a staging entry.
    private fun isStagingEntry(checkedPath: Path, entry: Path): Boolean {
        val isDescendant = entry != checkedPath
        return isDescendant && FileBrowserStaging.isStagingName(entry.fileName.toString())
    }

    private fun rejectProtectedDescendant(
        checkedPath: Path,
        entry: Path,
        attributes: BasicFileAttributes,
        ignoreRules: FileBrowserIgnoreRulesCache,
    ) {
        val isDescendant = entry != checkedPath
        val isProtected = attributes.isSymbolicLink || isIgnored(entry, attributes.isDirectory, ignoreRules)
        if (isDescendant && isProtected) {
            throw RestApiRequestException("Directory contains protected paths", HttpStatusCode.Forbidden)
        }
    }

    private fun containsReservedName(path: Path): Boolean {
        return directory.relativize(path).any { name -> isReservedComponent(name.toString()) }
    }

    private fun containsSymbolicLink(path: Path): Boolean {
        val pathsBelowRoot = generateSequence(path) { current -> current.parent }
            .takeWhile { current -> current != directory && current.startsWith(directory) }
        return pathsBelowRoot.any { current -> Files.isSymbolicLink(current) }
    }

    private fun isIgnoredByRules(path: Path, isDirectory: Boolean, ignoreRules: FileBrowserIgnoreRulesCache): Boolean {
        val directoriesAbove = generateSequence(path.parent) { current -> current.parent }
            .takeWhile { current -> current.startsWith(directory) }
        return directoriesAbove.any { ruleDirectory ->
            isIgnoredByRulesIn(ruleDirectory, path, isDirectory, ignoreRules)
        }
    }

    // Whether the ignore file in [ruleDirectory] ignores [path], which lies below it.
    private fun isIgnoredByRulesIn(
        ruleDirectory: Path,
        path: Path,
        isDirectory: Boolean,
        ignoreRules: FileBrowserIgnoreRulesCache,
    ): Boolean {
        val rules = ignoreRules.rulesOf(ruleDirectory)
        val relativePath = formatRelativePath(ruleDirectory, path)
        return rules.isIgnored(relativePath, isDirectory)
    }

    companion object {
        internal fun isReservedComponent(component: String): Boolean {
            return component == FileBrowserIgnoreRules.FILE_NAME ||
                component.equals(SERVER_INTERNAL_DIRECTORY, ignoreCase = true) ||
                FileBrowserStaging.isStagingName(component)
        }
    }
}
