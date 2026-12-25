package app.simplecloud.serverhost.runtime.minecraft.plugins.modrinth

import app.simplecloud.serverhost.runtime.minecraft.PlatformMapper
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginApiNotFoundException
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginLookup
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRelease
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRequest
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.fetchPluginApiJson
import app.simplecloud.serverhost.runtime.minecraft.plugins.platformAndMinecraftVersionFolder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Finds plugin releases on Modrinth ([apiUrl]). A project is a Modrinth project ID or slug; the server software is
 * mapped with [platformMapper] to a Modrinth loader, so that for example Purpur finds Paper plugins.
 */
class ModrinthPluginSource(
    private val client: OkHttpClient,
    private val platformMapper: PlatformMapper,
    private val apiUrl: HttpUrl = DEFAULT_API_URL,
) : PluginSource {

    // Without a server software there is no loader to ask Modrinth for.
    override fun findRelease(request: PluginRequest): PluginLookup = when {
        request.serverSoftware.isBlank() -> PluginLookup.Invalid(
            "The server software is unknown, so no Modrinth version can be picked for plugin ${request.pluginName}",
        )

        else -> findReleaseForSoftware(request)
    }

    private fun findReleaseForSoftware(request: PluginRequest): PluginLookup {
        val loader = platformMapper.mapPlatform(request.serverSoftware)
        val url = versionsUrl(request.project, request.minecraftVersion, loader)
        return try {
            val versions = fetchPluginApiJson<List<ModrinthVersion>>(client, url)
            selectRelease(versions, request, loader)
        } catch (_: PluginApiNotFoundException) {
            // Modrinth answers 404 only for a project it doesn't know, not for one without a matching version.
            PluginLookup.Unavailable("Modrinth has no project ${request.project}")
        } catch (error: IOException) {
            PluginLookup.Unavailable("Modrinth could not be asked: ${error.message}")
        } catch (error: IllegalArgumentException) {
            // An answer that doesn't decode (a SerializationException is one) or names an unsafe file.
            PluginLookup.Unavailable("Modrinth's answer can't be used: ${error.message}")
        }
    }

    // The mapped loader and the Minecraft version, as Modrinth is asked for them.
    override fun cacheFolder(request: PluginRequest): String {
        val loader = platformMapper.mapPlatform(request.serverSoftware)
        return platformAndMinecraftVersionFolder(loader, request.minecraftVersion)
    }

    private fun versionsUrl(project: String, minecraftVersion: String, loader: String): HttpUrl {
        val builder = apiUrl.newBuilder()
            .addPathSegment("project")
            .addPathSegment(project)
            .addPathSegment("version")
            .addQueryParameter("loaders", jsonArrayOf(loader))
        if (minecraftVersion.isNotBlank()) {
            builder.addQueryParameter("game_versions", jsonArrayOf(minecraftVersion))
        }
        return builder.build()
    }

    // The newest release, or the first version Modrinth lists if none is a release.
    private fun selectRelease(versions: List<ModrinthVersion>, request: PluginRequest, loader: String): PluginLookup {
        val releases = versions.filter { version -> version.versionType == RELEASE_VERSION_TYPE }
        val newestRelease = releases.maxByOrNull { version -> version.datePublished }
        val selected = newestRelease ?: versions.firstOrNull()
        return when (selected) {
            null -> PluginLookup.Unavailable(
                "No versions found for project '${request.project}' with Minecraft ${request.minecraftVersion} " +
                    "and loader '$loader'",
            )

            else -> releaseOf(selected)
        }
    }

    // The version's primary file, or its first one.
    private fun releaseOf(version: ModrinthVersion): PluginLookup {
        val primaryFile = version.files.firstOrNull { file -> file.primary }
        val file = primaryFile ?: version.files.firstOrNull()
        return when (file) {
            null -> PluginLookup.Unavailable("No files found in version ${version.name}")
            else -> PluginLookup.Found(PluginRelease(file.url, file.filename, version.versionNumber))
        }
    }

    private fun jsonArrayOf(value: String): String {
        val array = JsonArray(listOf(JsonPrimitive(value)))
        return array.toString()
    }

    private companion object {
        val DEFAULT_API_URL = "https://api.modrinth.com/v2/".toHttpUrl()
        const val RELEASE_VERSION_TYPE = "release"
    }
}
