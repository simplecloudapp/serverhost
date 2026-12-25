package app.simplecloud.serverhost.runtime.minecraft.plugins.hangar

import app.simplecloud.serverhost.runtime.minecraft.PlatformMapper
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginApiNotFoundException
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginLookup
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRelease
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRequest
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.fetchPluginApiJson
import app.simplecloud.serverhost.runtime.minecraft.plugins.platformAndMinecraftVersionFolder
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Finds plugin releases on Hangar ([apiUrl]), PaperMC's plugin repository. A project is a Hangar project slug. The
 * server software is mapped with [platformMapper] and named the Hangar way (`PAPER`, `VELOCITY`, `WATERFALL`), so
 * that for example Purpur finds Paper plugins. Only files hosted on Hangar are used.
 */
class HangarPluginSource(
    private val client: OkHttpClient,
    private val platformMapper: PlatformMapper,
    private val apiUrl: HttpUrl = DEFAULT_API_URL,
) : PluginSource {

    override fun findRelease(request: PluginRequest): PluginLookup {
        val mappedSoftware = platformMapper.mapPlatform(request.serverSoftware)
        val platform = mappedSoftware.uppercase()
        val url = versionsUrl(request.project, request.minecraftVersion, platform)
        return try {
            val versions = fetchPluginApiJson<HangarVersionsResponse>(client, url)
            selectRelease(versions.result, request, platform)
        } catch (_: PluginApiNotFoundException) {
            // Hangar answers 404 only for a project it doesn't know, not for one without a matching version.
            PluginLookup.Unavailable("Hangar has no project ${request.project}")
        } catch (error: IOException) {
            PluginLookup.Unavailable("Hangar could not be asked: ${error.message}")
        } catch (error: IllegalArgumentException) {
            // An answer that doesn't decode (a SerializationException is one) or names an unsafe file.
            PluginLookup.Unavailable("Hangar's answer can't be used: ${error.message}")
        }
    }

    // The mapped software and the Minecraft version, as Hangar is asked for them.
    override fun cacheFolder(request: PluginRequest): String {
        val mappedSoftware = platformMapper.mapPlatform(request.serverSoftware)
        return platformAndMinecraftVersionFolder(mappedSoftware, request.minecraftVersion)
    }

    private fun versionsUrl(project: String, minecraftVersion: String, platform: String): HttpUrl {
        val builder = apiUrl.newBuilder()
            .addPathSegment("projects")
            .addPathSegment(project)
            .addPathSegment("versions")
            .addQueryParameter("platform", platform)
        if (minecraftVersion.isNotBlank()) {
            builder.addQueryParameter("platformVersion", minecraftVersion)
        }
        return builder.build()
    }

    // The newest version with a file on Hangar for [platform]. Versions that only link to a file elsewhere are
    // skipped; such plugins can be installed from their URL instead.
    private fun selectRelease(versions: List<HangarVersion>, request: PluginRequest, platform: String): PluginLookup {
        val hostedReleases = versions.mapNotNull { version -> findHostedRelease(version, platform) }
        val newestHosted = hostedReleases.maxByOrNull { hosted -> hosted.createdAt }
        return when {
            versions.isEmpty() -> PluginLookup.Unavailable(
                "No versions found for project '${request.project}' with Minecraft ${request.minecraftVersion} " +
                    "and platform '$platform'",
            )

            newestHosted == null -> PluginLookup.Unavailable(
                "Not found: this plugin is only available outside Hangar (project '${request.project}', " +
                    "platform '$platform')",
            )

            else -> PluginLookup.Found(newestHosted.release)
        }
    }

    // The version's file on Hangar for [platform], or null if it has none there.
    private fun findHostedRelease(version: HangarVersion, platform: String): HostedRelease? {
        val download = version.downloads[platform]
        val url = download?.downloadUrl
        val fileName = download?.fileInfo?.name
        return when {
            url == null || fileName == null -> null
            else -> HostedRelease(PluginRelease(url, fileName, version.name), version.createdAt)
        }
    }

    private data class HostedRelease(val release: PluginRelease, val createdAt: String)

    private companion object {
        val DEFAULT_API_URL = "https://hangar.papermc.io/api/v1/".toHttpUrl()
    }
}
