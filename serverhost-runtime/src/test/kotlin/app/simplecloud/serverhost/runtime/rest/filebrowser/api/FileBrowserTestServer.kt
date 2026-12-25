package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.controller.ControllerTokenVerifier
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.TestFileBrowser
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.test.testServerDirectories
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.ServerSocket
import java.nio.file.Path
import java.util.Base64

/**
 * The file browser HTTP API for [root] on a free local port, behind a controller that accepts every token. Requests
 * carry a token with the permissions a test names, so tests check what the routes allow.
 */
internal class FileBrowserTestServer(
    private val root: Path,
    secretAccess: SecretFileAccessCoordinator = SecretFileAccessCoordinator(),
    deployments: ServerDeployments = TestFileBrowser.noopDeployments(root),
) : AutoCloseable {

    private val port = ServerSocket(0).use { socket -> socket.localPort }
    private val fileBrowser = FileBrowserHttpServer(
        host = HOST,
        port = port,
        roots = listOf(root),
        cachePath = root.resolve("cache"),
        tokenVerifier = ControllerTokenVerifier("http://controller.test", acceptingControllerClient()),
        networkId = NETWORK_ID,
        serverhostId = SERVERHOST_ID,
        deployments = deployments,
        serverDirectories = testServerDirectories(root),
        secretFileAccessCoordinator = secretAccess,
        installDirectory = root,
    )
    private val server: EmbeddedServer<*, *> =
        embeddedServer(Netty, host = HOST, port = port) { fileBrowser.installModule(this) }.start(wait = false)
    private val client = OkHttpClient()

    /** Sends [method] to [pathAndQuery] with a token that grants [grants]; [body] is sent as JSON when given. */
    fun send(
        method: String,
        pathAndQuery: String,
        grants: List<Grant>,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Response {
        val requestBody = when {
            body != null -> body.toRequestBody(JSON)
            method in METHODS_WITH_BODY -> ByteArray(0).toRequestBody()
            else -> null
        }
        val builder = Request.Builder()
            .url("http://$HOST:$port$pathAndQuery")
            .header("X-Network-ID", NETWORK_ID)
            .header("Authorization", "Bearer ${tokenGranting(grants)}")
            .method(method, requestBody)
        for ((name, value) in headers) {
            builder.header(name, value)
        }
        return client.newCall(builder.build()).execute()
    }

    override fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        server.stop(100, 1_000)
    }

    /** A permission on [path] below the test root: `filebrowser` [action], or `*` for every action. */
    data class Grant(val action: String, val path: String)

    companion object {
        const val NETWORK_ID = "network-1"
        const val SERVERHOST_ID = "serverhost-1"
        private const val HOST = "127.0.0.1"
        private val JSON = "application/json".toMediaType()
        private val METHODS_WITH_BODY = setOf("POST", "PUT", "PATCH")

        /** A token for [NETWORK_ID] whose permissions grant [grants] on this serverhost's install root. */
        internal fun tokenGranting(grants: List<Grant>): String {
            val permissions = grants.joinToString(",") { grant ->
                """{"resource":"filebrowser","action":"${grant.action}","resourceId":"$SERVERHOST_ID/install/${grant.path}"}"""
            }
            val claims = """{"organizations":[{"networkId":"$NETWORK_ID","permissions":[$permissions]}]}"""
            val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toByteArray())
            return "header.$payload.signature"
        }

        /** A client for the controller that verifies every token for [NETWORK_ID] and [SERVERHOST_ID]. */
        internal fun acceptingControllerClient(): OkHttpClient {
            val verifiedBody = """{"valid":true,"network_id":"$NETWORK_ID","serverhost_id":"$SERVERHOST_ID"}"""
            return OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(verifiedBody.toResponseBody(JSON))
                        .build()
                }
                .build()
        }
    }
}
