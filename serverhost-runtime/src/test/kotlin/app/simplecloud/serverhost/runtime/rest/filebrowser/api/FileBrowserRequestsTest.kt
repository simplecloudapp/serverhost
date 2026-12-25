package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.auth.RestApiAuth
import app.simplecloud.serverhost.runtime.rest.controller.ControllerTokenVerifier
import app.simplecloud.serverhost.runtime.rest.filebrowser.api.FileBrowserTestServer.Companion.acceptingControllerClient
import app.simplecloud.serverhost.runtime.rest.filebrowser.api.FileBrowserTestServer.Companion.tokenGranting
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserPathResolver
import app.simplecloud.serverhost.runtime.test.RecordedLogMessages
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.io.TempDir
import java.net.ServerSocket
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class FileBrowserRequestsTest {

    @TempDir
    lateinit var root: Path

    // The response is complete before the route fails, so only the log can tell.
    @Test
    fun `a request that fails after its response started is logged as such`() {
        val requests = FileBrowserRequests(
            auth = RestApiAuth(
                ControllerTokenVerifier("http://controller.test", acceptingControllerClient()),
                FileBrowserTestServer.NETWORK_ID,
                FileBrowserTestServer.SERVERHOST_ID,
                installRootId = "install",
            ),
            pathResolver = FileBrowserPathResolver(listOf(root)),
            ioDispatcher = Dispatchers.IO,
        )
        val port = ServerSocket(0).use { socket -> socket.localPort }
        val server = embeddedServer(Netty, host = HOST, port = port) {
            routing {
                get("/fails-after-responding") {
                    requests.respondAuthenticated(this) {
                        call.respondText("responded")
                        error("failed after responding")
                    }
                }
            }
        }.start(wait = false)
        val request = Request.Builder()
            .url("http://$HOST:$port/fails-after-responding")
            .header("X-Network-ID", FileBrowserTestServer.NETWORK_ID)
            .header("Authorization", "Bearer ${tokenGranting(emptyList())}")
            .build()

        try {
            val (body, errors) = startRecordingErrors(FileBrowserRequests::class.java).use { recorded ->
                val body = OkHttpClient().newCall(request).execute().use { response -> response.body?.string() }
                awaitMessage(recorded)
                body to recorded.messages.toList()
            }

            assertEquals("responded", body)
            assertEquals(listOf("File browser request failed after its response had started"), errors)
        } finally {
            server.stop(100, 1_000)
        }
    }

    // The route logs after the client got the whole response.
    private fun awaitMessage(recorded: RecordedLogMessages) {
        val deadline = System.currentTimeMillis() + 5_000
        while (recorded.messages.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
    }
}
