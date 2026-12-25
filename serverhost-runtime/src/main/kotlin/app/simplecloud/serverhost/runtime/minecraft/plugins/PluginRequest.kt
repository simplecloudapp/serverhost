package app.simplecloud.serverhost.runtime.minecraft.plugins

/**
 * Which plugin a server start wants: [project] in the source (a slug, project ID or resource ID), for the
 * [minecraftVersion] and the [serverSoftware] of the server, as its blueprint names it. Each [PluginSource] maps the
 * software to its own platform names. [pluginName] is the plugin's name in the blueprint.
 *
 * @param minecraftVersion the Minecraft version the plugin assignment forces if it sets one, otherwise the server's;
 * "" for any version
 */
data class PluginRequest(
    val project: String,
    val minecraftVersion: String,
    val serverSoftware: String,
    val pluginName: String,
)
