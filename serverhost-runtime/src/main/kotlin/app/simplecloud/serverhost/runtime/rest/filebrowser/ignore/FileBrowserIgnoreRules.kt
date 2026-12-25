package app.simplecloud.serverhost.runtime.rest.filebrowser.ignore

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readLines

/**
 * The rules of one directory's `.filebrowserignore` file. Each line is a glob, matched against paths relative to that
 * directory: a trailing `/` matches only directories, a leading `/` or an inner `/` anchors the glob to the
 * directory, and other globs match at any depth. Empty lines and lines starting with `#` are skipped. Negations (lines
 * starting with `!`) are not supported and dropped. The file browser refuses every request for a matched path, and
 * for anything below a matched directory; it doesn't only hide them from listings.
 */
class FileBrowserIgnoreRules private constructor(
    private val matchers: List<IgnoreMatcher>,
) {

    fun isIgnored(relativePath: String, isDirectory: Boolean): Boolean {
        val normalizedPath = relativePath.replace('\\', '/').trim('/')
        if (normalizedPath.isBlank()) {
            return false
        }

        if (matchesIgnoreRule(normalizedPath, isDirectory)) {
            return true
        }

        val parentPaths = collectParentPaths(normalizedPath)
        return parentPaths.any { parentPath ->
            matchesIgnoreRule(parentPath, isDirectory = true)
        }
    }

    private fun matchesIgnoreRule(relativePath: String, isDirectory: Boolean): Boolean {
        return matchers.any { matcher -> matcher.matches(relativePath, isDirectory) }
    }

    private fun collectParentPaths(path: String): Sequence<String> {
        return generateSequence(path.lastIndexOf('/')) { index -> path.lastIndexOf('/', startIndex = index - 1) }
            .takeWhile { index -> index > 0 }
            .map { index -> path.substring(0, index) }
    }

    companion object {
        const val FILE_NAME = ".filebrowserignore"

        private val NONE = FileBrowserIgnoreRules(emptyList())

        fun load(directory: Path): FileBrowserIgnoreRules {
            val ignoreFile = directory.resolve(FILE_NAME)
            if (!Files.isRegularFile(ignoreFile)) {
                return NONE
            }

            val matchers = ignoreFile.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
                .map { IgnoreMatcher.from(it) }

            return FileBrowserIgnoreRules(matchers)
        }
    }
}
