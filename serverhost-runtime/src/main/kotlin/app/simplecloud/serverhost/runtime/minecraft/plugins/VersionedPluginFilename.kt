package app.simplecloud.serverhost.runtime.minecraft.plugins

/**
 * The name a plugin jar is cached and installed under: [filename] with `-<version>` before `.jar`, unless it contains
 * the version already. Other files, and a blank [version], keep their name. [filename] must be a plain file name (see
 * [PluginRelease]); characters of [version] that a file name can't have become `-`.
 */
internal fun versionedPluginFilename(filename: String, version: String): String {
    val trimmedVersion = version.trim()
    if (trimmedVersion.isEmpty()) return filename

    val extensionIndex = filename.lastIndexOf('.')
    if (extensionIndex == -1) return filename

    val extension = filename.substring(extensionIndex)
    if (!extension.equals(".jar", ignoreCase = true)) return filename

    val safeVersion = trimmedVersion.toSafeFilenameSegment()
    if (safeVersion.isBlank()) return filename

    val baseName = filename.substring(0, extensionIndex)
    if (baseName.containsVersionToken(trimmedVersion) || baseName.containsVersionToken(safeVersion)) {
        return filename
    }

    return "$baseName-$safeVersion$extension"
}

private fun String.containsVersionToken(version: String): Boolean = indices.any { index ->
    regionMatches(index, version, 0, version.length, ignoreCase = true) && isVersionTokenAt(index, version.length)
}

private fun String.isVersionTokenAt(index: Int, versionLength: Int): Boolean {
    val beforeVersion = index == 0 || this[index - 1].isVersionTokenBoundary()
    val afterIndex = index + versionLength
    val afterVersion = afterIndex == length || this[afterIndex].isVersionTokenBoundary()
    return beforeVersion && afterVersion
}

// Replaces the characters a file name can't have with `-`, collapses repeated `-` and trims `-`, `.` and spaces.
private fun String.toSafeFilenameSegment(): String {
    val replaced = map { char -> replaceUnsafeFilenameChar(char) }.joinToString("")
    val collapsed = replaced.replace(repeatedDashes, "-")
    return collapsed.trim('-', '.', ' ')
}

private fun replaceUnsafeFilenameChar(char: Char): Char {
    return when {
        char < ' ' || char in unsafeFilenameChars -> '-'
        else -> char
    }
}

private val repeatedDashes = Regex("-+")

private val unsafeFilenameChars = setOf('<', '>', ':', '"', '/', '\\', '|', '?', '*')

private val versionTokenBoundaries = setOf('-', '_', '.', ' ', '(', ')', '+', '[', ']')

private fun Char.isVersionTokenBoundary(): Boolean = this in versionTokenBoundaries
