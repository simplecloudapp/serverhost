package app.simplecloud.serverhost.runtime.minecraft.plugins

/**
 * Whether [name] is a plain file name: one that names a file in the directory it is resolved against and nothing else.
 * It isn't blank, `.` or `..`, and holds no path separator and no NUL. Plugin file names from a repository or from a
 * blueprint must be plain, and so must every folder name of a plugin's cache folder, so that a plugin can't be saved
 * outside the plugin cache.
 */
internal fun isPlainFileName(name: String): Boolean {
    val separator = '/' in name || '\\' in name
    val directoryName = name == "." || name == ".."
    val nul = '\u0000' in name
    return name.isNotBlank() && !separator && !directoryName && !nul
}
