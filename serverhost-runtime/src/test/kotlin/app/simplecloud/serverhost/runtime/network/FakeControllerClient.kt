package app.simplecloud.serverhost.runtime.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Answers controller requests by path, without a network, and records the requested paths. A path answers with its
 * responses (status and body) in order and then repeats the last one; a path without responses answers 404. The status
 * [CONNECTION_FAILURE] fails the request with an I/O error instead.
 */
class FakeControllerClient(private val responses: Map<String, List<Pair<Int, String>>>) {
    val requestedPaths = CopyOnWriteArrayList<String>()

    private val requestCounts = ConcurrentHashMap<String, AtomicInteger>()

    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            requestedPaths += path
            val (code, body) = nextResponse(path)
            if (code == CONNECTION_FAILURE) {
                throw IOException("connection refused")
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("fake")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
        .build()

    private fun nextResponse(path: String): Pair<Int, String> {
        val pathResponses = responses[path] ?: return 404 to "{}"
        val requestIndex = requestCounts.computeIfAbsent(path) { AtomicInteger() }.getAndIncrement()
        val responseIndex = requestIndex.coerceAtMost(pathResponses.lastIndex)
        return pathResponses[responseIndex]
    }

    companion object {
        const val CONNECTION_FAILURE = -1
    }
}
