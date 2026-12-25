package app.simplecloud.serverhost.runtime.minecraft.plugins.spigot

import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginLookup
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRelease
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRequest
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.fetchPluginApiJson
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Finds the latest release of a SpigotMC resource through Spiget ([apiUrl]). A project is a numeric resource ID; the
 * server software doesn't matter. Spiget names no file, so the release is saved as `<plugin name>.jar`.
 */
class SpigetPluginSource(
    private val client: OkHttpClient,
    private val apiUrl: HttpUrl = DEFAULT_API_URL,
) : PluginSource {

    override fun findRelease(request: PluginRequest): PluginLookup {
        val resourceId = request.project.toIntOrNull()
        return when (resourceId) {
            null -> PluginLookup.Invalid(
                "Invalid Spigot resource ID: ${request.project} for plugin ${request.pluginName}",
            )

            else -> findResourceRelease(resourceId, request)
        }
    }

    // Spiget doesn't filter by Minecraft version, so the folder names only the server software.
    override fun cacheFolder(request: PluginRequest): String = request.serverSoftware

    private fun findResourceRelease(resourceId: Int, request: PluginRequest): PluginLookup {
        val resourceUrl = apiUrl.newBuilder()
            .addPathSegment("resources")
            .addPathSegment(resourceId.toString())
            .build()
        val downloadUrl = resourceUrl.newBuilder().addPathSegment("download").build()
        val fileName = "${request.pluginName.lowercase()}.jar"
        return try {
            val resource = fetchPluginApiJson<SpigetResponse>(client, resourceUrl)
            PluginLookup.Found(PluginRelease(downloadUrl.toString(), fileName, resource.version.id.toString()))
        } catch (error: IOException) {
            PluginLookup.Unavailable("Spiget could not be asked: ${error.message}")
        } catch (error: IllegalArgumentException) {
            // An answer that does not decode (a SerializationException is one), or a plugin name unsafe as a file name.
            PluginLookup.Unavailable("Spiget's answer can't be used: ${error.message}")
        }
    }

    private companion object {
        val DEFAULT_API_URL = "https://api.spiget.org/v2/".toHttpUrl()
    }
}
