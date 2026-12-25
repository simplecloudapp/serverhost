package app.simplecloud.serverhost.runtime.update

import java.io.File

/** The entries of a list variable such as `PATH`, trimmed and without empty ones; none for `null`. */
internal fun splitPathList(value: String?): List<String> {
    val entries = value.orEmpty().split(File.pathSeparator)
    val trimmedEntries = entries.map(String::trim)
    return trimmedEntries.filter(String::isNotEmpty)
}
