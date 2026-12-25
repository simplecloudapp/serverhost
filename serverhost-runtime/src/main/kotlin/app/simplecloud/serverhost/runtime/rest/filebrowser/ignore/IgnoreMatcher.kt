package app.simplecloud.serverhost.runtime.rest.filebrowser.ignore

import java.nio.file.FileSystems
import java.nio.file.PathMatcher

class IgnoreMatcher(
    private val directoryOnly: Boolean,
    private val matchers: List<PathMatcher>,
) {

    fun matches(relativePath: String, isDirectory: Boolean): Boolean {
        if (directoryOnly && !isDirectory) {
            return false
        }

        val path = FileSystems.getDefault().getPath(relativePath)
        return matchers.any { it.matches(path) }
    }

    companion object {
        fun from(pattern: String): IgnoreMatcher {
            val directoryOnly = pattern.endsWith("/")
            val anchoredToScope = pattern.startsWith("/")
            val cleanPattern = pattern
                .trimStart('/')
                .trimEnd('/')
                .replace('\\', '/')

            val patterns = buildList {
                when {
                    anchoredToScope || cleanPattern.contains('/') -> {
                        add(cleanPattern)
                        if (directoryOnly) {
                            add("$cleanPattern/**")
                        }
                    }

                    else -> {
                        add(cleanPattern)
                        add("**/$cleanPattern")
                        if (directoryOnly) {
                            add("$cleanPattern/**")
                            add("**/$cleanPattern/**")
                        }
                    }
                }
            }

            val matchers = patterns.map { FileSystems.getDefault().getPathMatcher("glob:$it") }
            return IgnoreMatcher(directoryOnly, matchers)
        }
    }
}
