package app.simplecloud.serverhost.runtime.minecraft.plugins

/**
 * A plugin release a [PluginSource] found: where to download it, the [fileName] to save it under and its [version].
 * The file name comes from the repository, so a name that could leave the directory it is saved in is rejected.
 *
 * @throws IllegalArgumentException if [fileName] isn't a plain file name (see [isPlainFileName])
 */
data class PluginRelease(
    val downloadUrl: String,
    val fileName: String,
    val version: String,
) {
    init {
        require(isPlainFileName(fileName)) { "Unsafe plugin file name: $fileName" }
    }
}
