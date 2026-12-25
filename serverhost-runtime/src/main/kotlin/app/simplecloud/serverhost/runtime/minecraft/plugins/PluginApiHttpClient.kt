package app.simplecloud.serverhost.runtime.minecraft.plugins

import app.simplecloud.serverhost.runtime.launcher.AppVersion
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TIMEOUT_SECONDS = 5L
private const val HTTP_NOT_FOUND = 404

/** Sent with every plugin repository request; Modrinth asks every client to identify itself. */
internal val PLUGIN_API_USER_AGENT = "SimpleCloud-Serverhost/${AppVersion.CURRENT ?: "unknown"}"

internal val pluginApiJson = Json { ignoreUnknownKeys = true }

/** A plugin repository API answered [url] with HTTP 404: it doesn't know what the URL names, such as a project. */
internal class PluginApiNotFoundException(url: HttpUrl) : IOException("$url answered HTTP 404")

/**
 * The HTTP client for the plugin repository APIs (Modrinth, Hangar, Spiget), with short timeouts.
 */
internal fun pluginApiHttpClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()
}

/**
 * Gets [url] from a plugin repository API with [client] and decodes the JSON answer as a [T].
 *
 * Reified, so that the decoder is found from the type; detekt can't resolve the `serializer()` functions that the
 * serialization compiler plugin generates.
 *
 * @throws PluginApiNotFoundException if the answer is HTTP 404
 * @throws IOException if the request fails or the answer is another status that isn't 2xx
 * @throws kotlinx.serialization.SerializationException if the answer doesn't decode
 */
internal inline fun <reified T> fetchPluginApiJson(client: OkHttpClient, url: HttpUrl): T {
    val body = fetchPluginApiBody(client, url)
    return pluginApiJson.decodeFromString<T>(body)
}

/**
 * Gets [url] from a plugin repository API with [client] and returns the body of the answer.
 *
 * @throws PluginApiNotFoundException if the answer is HTTP 404
 * @throws IOException if the request fails or the answer is another status that isn't 2xx
 */
internal fun fetchPluginApiBody(client: OkHttpClient, url: HttpUrl): String {
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", PLUGIN_API_USER_AGENT)
        .build()
    client.newCall(request).execute().use { response ->
        when {
            response.code == HTTP_NOT_FOUND -> throw PluginApiNotFoundException(url)
            !response.isSuccessful -> throw IOException("$url answered HTTP ${response.code}")
        }
        return response.body?.string().orEmpty()
    }
}
