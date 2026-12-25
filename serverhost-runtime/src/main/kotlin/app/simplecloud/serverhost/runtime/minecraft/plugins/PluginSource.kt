package app.simplecloud.serverhost.runtime.minecraft.plugins

/**
 * A plugin repository the serverhost installs plugins from (Modrinth, Hangar, Spigot). It exists so that loading a
 * plugin is the same for every repository: each one turns the same [PluginRequest] into its own API call and its
 * answer into the same [PluginLookup].
 */
interface PluginSource {

    /**
     * Finds the release of the plugin that [request] names. A lookup that fails as expected, such as when the
     * repository can't be reached, is answered as [PluginLookup.Unavailable], not thrown.
     */
    fun findRelease(request: PluginRequest): PluginLookup

    /**
     * The folder, below the project's folder in this source's plugin cache, that the releases [request] finds are
     * cached in. It is computed without asking the repository, so that a cached release is found while the
     * repository can't be reached; it may have several names, separated by `/`.
     */
    fun cacheFolder(request: PluginRequest): String
}

/** The cache folder of a source that looks plugins up for [platform] and [minecraftVersion] ("" for any). */
internal fun platformAndMinecraftVersionFolder(platform: String, minecraftVersion: String): String {
    return when {
        minecraftVersion.isEmpty() -> platform
        else -> "$platform/$minecraftVersion"
    }
}
