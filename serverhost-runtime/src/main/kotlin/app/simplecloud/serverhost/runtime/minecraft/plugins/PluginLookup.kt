package app.simplecloud.serverhost.runtime.minecraft.plugins

/** What a [PluginSource] found for a [PluginRequest]. */
sealed interface PluginLookup {

    data class Found(val release: PluginRelease) : PluginLookup

    /**
     * The source has no matching release, doesn't know the project, or couldn't be asked; [reason] says which. A
     * cached version is installed instead, so that a project removed from the source keeps its cached version.
     */
    data class Unavailable(val reason: String) : PluginLookup

    /**
     * The request can't name a release of this source, such as a Spigot resource ID that isn't a number; [reason] says
     * why. No cached version is installed instead.
     */
    data class Invalid(val reason: String) : PluginLookup
}
