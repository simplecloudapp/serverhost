package app.simplecloud.serverhost.runtime.rest.gateway

import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.BufferedSource
import okio.ByteString
import okio.ForwardingSource
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ServerhostGatewayTunnelClientTest {

    private val servers = Collections.synchronizedList(mutableListOf<MockWebServer>())

    @AfterTest
    fun stopServers() {
        for (server in servers) {
            server.shutdown()
        }
    }

    @Test
    fun `streams a large body in base64 frames below the tunnel message limit`() {
        val responseBytes = ByteArray(12 * 1024 * 1024 + 17) { index -> (index % 251).toByte() }
        val fileBrowser = startServer()
        fileBrowser.enqueue(MockResponse().setBody(Buffer().write(responseBytes)))
        val tunnelClient = tunnelClient(localClient = OkHttpClient(), localBaseUrl = fileBrowser.url("/").toString())
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "large", path = "/download", streamResponse = true))

        val frames = webSocket.frames()
        val start = frames.first()
        val bodyFrames = frames.drop(1).dropLast(1)
        val end = frames.last()
        val contentLength = start.headers.entries.single { (name) -> name.equals("Content-Length", ignoreCase = true) }
        assertEquals(200, start.status)
        assertTrue(frames.all { frame -> frame.stream })
        assertEquals(listOf(responseBytes.size.toString()), contentLength.value)
        assertTrue(bodyFrames.all { frame -> frame.status == 0 })
        assertTrue(end.end)
        assertTrue(webSocket.messages.all { message -> message.toByteArray(StandardCharsets.UTF_8).size < 512 * 1024 })
        assertContentEquals(responseBytes, joinBodies(bodyFrames))
    }

    @Test
    fun `forwards buffered requests with their body`() {
        val tunnelClient = tunnelClient { chain ->
            val request = chain.request()
            val requestBody = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            response(request, 201, "${request.method} ${request.url.encodedPath} $requestBody")
        }
        val webSocket = RecordingWebSocket()
        val message = request(
            id = "buffered",
            method = "POST",
            path = "/files",
            headers = mapOf("Content-Type" to listOf("text/plain")),
            body = base64("hello"),
        )

        tunnelClient.handleMessage(webSocket, message)

        val frame = webSocket.frames().single()
        assertEquals("buffered", frame.id)
        assertEquals(201, frame.status)
        assertEquals(false, frame.stream)
        assertEquals("POST /files hello", decodeBody(frame))
    }

    @Test
    fun `does not send a body for GET requests`() {
        val tunnelClient =
            tunnelClient { chain -> response(chain.request(), 200, "body=${chain.request().body != null}") }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "get", path = "/files", body = base64("ignored")))

        assertEquals("body=false", decodeBody(webSocket.frames().single()))
    }

    @Test
    fun `fills in defaults for fields the gateway sends as null`() {
        val tunnelClient = tunnelClient { chain -> response(chain.request(), 200, "listed") }
        val webSocket = RecordingWebSocket()
        val message = """{"id":"nulls","method":"GET","path":"/files","headers":null,"body":null,"cancel":null}"""

        tunnelClient.handleMessage(webSocket, message)

        assertEquals("listed", decodeBody(webSocket.frames().single()))
    }

    @Test
    fun `drops a message without an ID and goes on with the next one`() {
        val tunnelClient = tunnelClient { chain -> response(chain.request(), 200, "listed") }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, """{"method":"GET","path":"/files"}""")
        tunnelClient.handleMessage(webSocket, request(id = "next", path = "/files"))

        val answeredIds = webSocket.frames().map { frame -> frame.id }
        assertEquals(listOf("next"), answeredIds)
    }

    @Test
    fun `answers a path that does not start with a slash with bad gateway`() {
        val localCalls = AtomicInteger()
        val tunnelClient = tunnelClient { chain ->
            localCalls.incrementAndGet()
            response(chain.request(), 200, "unused")
        }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "relative", path = "files"))

        val frame = webSocket.frames().single()
        assertEquals("relative", frame.id)
        assertEquals(502, frame.status)
        assertEquals("Tunnel request path must start with /", frame.error)
        assertEquals(0, localCalls.get())
    }

    @Test
    fun `answers a buffered body over the limit with 413`() {
        val tunnelClient =
            tunnelClient(maxResponseBodyBytes = 4) { chain -> response(chain.request(), 200, "too long") }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "large", path = "/files"))

        val frame = webSocket.frames().single()
        assertEquals(413, frame.status)
        assertEquals("serverhost gateway response body is too large", decodeBody(frame))
    }

    @Test
    fun `answers a response larger than one tunnel message with 413`() {
        val body = "x".repeat(400)
        val tunnelClient = tunnelClient(maxTunnelMessageBytes = 300) { chain -> response(chain.request(), 200, body) }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "large", path = "/files"))

        val message = webSocket.messages.single()
        val frame = decodeFrame(message)
        assertEquals(413, frame.status)
        assertTrue(message.toByteArray(StandardCharsets.UTF_8).size <= 300)
    }

    @Test
    fun `reports bad gateway when a streaming request fails before the response starts`() {
        val tunnelClient = tunnelClient { throw IOException("connection refused") }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "stream", path = "/logs", streamResponse = true))

        val frame = webSocket.frames().single()
        assertEquals(502, frame.status)
        assertEquals("connection refused", frame.error)
        assertEquals(true, frame.stream)
        assertEquals(true, frame.end)
    }

    @Test
    fun `ends a started streaming response without a status when the body fails`() {
        val tunnelClient = tunnelClient { chain ->
            val failingBody = object : ResponseBody() {
                override fun contentType(): MediaType? = null

                override fun contentLength(): Long = -1

                override fun source(): BufferedSource = object : ForwardingSource(Buffer()) {
                    override fun read(sink: Buffer, byteCount: Long): Long = throw IOException("stream broken")
                }.buffer()
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(failingBody)
                .build()
        }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "stream", path = "/logs", streamResponse = true))

        val frames = webSocket.frames()
        assertEquals(2, frames.size)
        assertEquals(200, frames.first().status)
        assertEquals(0, frames.last().status)
        assertEquals("stream broken", frames.last().error)
        assertEquals(true, frames.last().end)
    }

    @Test
    fun `reports bad gateway when the response start cannot be sent`() {
        val tunnelClient = tunnelClient { chain -> response(chain.request(), 200, "logs") }
        val webSocket = RecordingWebSocket(rejectFirstMessage = true)

        tunnelClient.handleMessage(webSocket, request(id = "stream", path = "/logs", streamResponse = true))

        val frame = webSocket.frames().single()
        assertEquals(502, frame.status)
        assertEquals("Streaming response frame could not be queued", frame.error)
        assertEquals(true, frame.end)
    }

    @Test
    fun `drops a request with the ID of an active one`() {
        val queue = QueueingExecutor()
        val tunnelClient =
            tunnelClient(executor = queue) { chain -> response(chain.request(), 200, chain.request().url.encodedPath) }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "same", path = "/first"))
        tunnelClient.handleMessage(webSocket, request(id = "same", path = "/second"))
        queue.runAll()

        val frame = webSocket.frames().single()
        assertEquals("same", frame.id)
        assertEquals("/first", decodeBody(frame))
    }

    @Test
    fun `a cancel reaches a request that is still queued`() {
        val localCalls = AtomicInteger()
        val queue = QueueingExecutor()
        val tunnelClient = tunnelClient(executor = queue) { chain ->
            localCalls.incrementAndGet()
            response(chain.request(), 200, "unused")
        }
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "queued", path = "/files"))
        tunnelClient.handleMessage(webSocket, """{"id":"queued","cancel":true}""")
        queue.runAll()

        assertEquals(0, localCalls.get())
        assertEquals(emptyList(), webSocket.messages)
    }

    @Test
    fun `a cancel ends a running request without an answer`() {
        val fileBrowser = startServer()
        fileBrowser.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val tunnelClient = tunnelClient(
            localClient = localFileBrowserHttpClient(),
            localBaseUrl = fileBrowser.url("/").toString(),
        )
        val webSocket = RecordingWebSocket()

        val worker = thread { tunnelClient.handleMessage(webSocket, request(id = "running", path = "/compress")) }
        val forwarded = fileBrowser.takeRequest(10, TimeUnit.SECONDS)
        tunnelClient.handleMessage(webSocket, """{"id":"running","cancel":true}""")
        worker.join(TimeUnit.SECONDS.toMillis(10))

        assertNotNull(forwarded)
        assertFalse(worker.isAlive)
        assertEquals(emptyList(), webSocket.messages)
    }

    // The gateway answers 504 after 120 s and never cancels a request whose answer hasn't started, so the call ends
    // itself and frees its worker for the requests queued behind it.
    @Test
    fun `a buffered call that hangs ends after its timeout and frees its worker`() {
        val fileBrowser = startServer()
        fileBrowser.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val tunnelClient = tunnelClient(
            localClient = localFileBrowserHttpClient(),
            localBaseUrl = fileBrowser.url("/").toString(),
            answerStartTimeout = ANSWER_START_TIMEOUT,
        )
        val webSocket = RecordingWebSocket()

        val worker = thread { tunnelClient.handleMessage(webSocket, request(id = "hangs", path = "/compress")) }
        worker.join(TimeUnit.SECONDS.toMillis(10))

        assertFalse(worker.isAlive)
        assertEquals(emptyList(), webSocket.messages)
    }

    // The deployed gateway streams every request, so this is the call that would otherwise hold a worker for good.
    @Test
    fun `a streamed call whose answer never starts ends after its timeout and frees its worker`() {
        val fileBrowser = startServer()
        fileBrowser.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val tunnelClient = tunnelClient(
            localClient = localFileBrowserHttpClient(),
            localBaseUrl = fileBrowser.url("/").toString(),
            answerStartTimeout = ANSWER_START_TIMEOUT,
        )
        val webSocket = RecordingWebSocket()
        val hangingRequest = request(id = "hangs", path = "/compress", streamResponse = true)

        val worker = thread { tunnelClient.handleMessage(webSocket, hangingRequest) }
        worker.join(TimeUnit.SECONDS.toMillis(10))

        assertFalse(worker.isAlive)
        assertEquals(emptyList(), webSocket.messages)
    }

    // The gateway's 120 s count from sending, so a request that waited for a worker past the limit was answered 504
    // already, and running it then could still delete or move files.
    @Test
    fun `a request that waits for a worker past the answer start limit is never forwarded`() {
        val fileBrowser = startServer()
        fileBrowser.enqueue(MockResponse().setBody("slow download").setBodyDelay(1, TimeUnit.SECONDS))
        fileBrowser.enqueue(MockResponse().setBody("unused"))
        fileBrowser.enqueue(MockResponse().setBody("unused"))
        val singleWorker = Executors.newSingleThreadExecutor()
        val tunnelClient = tunnelClient(
            localClient = localFileBrowserHttpClient(),
            localBaseUrl = fileBrowser.url("/").toString(),
            executor = singleWorker,
            answerStartTimeout = ANSWER_START_TIMEOUT,
        )
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "slow", path = "/download", streamResponse = true))
        tunnelClient.handleMessage(webSocket, request(id = "buffered", method = "DELETE", path = "/files"))
        tunnelClient.handleMessage(
            webSocket,
            request(id = "streamed", method = "DELETE", path = "/files", streamResponse = true),
        )
        singleWorker.shutdown()
        val workerDone = singleWorker.awaitTermination(10, TimeUnit.SECONDS)

        val answeredIds = webSocket.frames().map { frame -> frame.id }
        assertTrue(workerDone)
        assertEquals(1, fileBrowser.requestCount)
        assertEquals(setOf("slow"), answeredIds.toSet())
    }

    // A download may take longer than the wait for its start; the gateway cancels it when it stops waiting.
    @Test
    fun `a streamed call is not ended by the answer start timeout once its answer has started`() {
        val fileBrowser = startServer()
        fileBrowser.enqueue(MockResponse().setBody("slow download").setBodyDelay(700, TimeUnit.MILLISECONDS))
        val tunnelClient = tunnelClient(
            localClient = localFileBrowserHttpClient(),
            localBaseUrl = fileBrowser.url("/").toString(),
            answerStartTimeout = ANSWER_START_TIMEOUT,
        )
        val webSocket = RecordingWebSocket()

        tunnelClient.handleMessage(webSocket, request(id = "slow", path = "/download", streamResponse = true))

        val frames = webSocket.frames()
        assertEquals(200, frames.first().status)
        assertTrue(frames.last().end)
        assertEquals("slow download", String(joinBodies(frames.drop(1).dropLast(1))))
    }

    @Test
    fun `local calls have no read timeout`() {
        val localClient = localFileBrowserHttpClient()

        assertEquals(0, localClient.readTimeoutMillis)
    }

    // The error's message would quote the part of the message around the error, here the Authorization header.
    @Test
    fun `an invalid message is logged with its request ID and without its content`() {
        val tunnelClient = tunnelClient { chain -> response(chain.request(), 200, "unused") }
        val webSocket = RecordingWebSocket()
        val invalidMessage = """{"id":"invalid","headers":{"Authorization":"Bearer secret-token"}}"""

        val warnings = startRecordingWarnings(ServerhostGatewayTunnelClient::class.java).use { recorded ->
            tunnelClient.handleMessage(webSocket, invalidMessage)
            recorded.messages.toList()
        }

        val expected = "Dropped an invalid serverhost gateway message (request invalid): JsonDecodingException"
        assertEquals(listOf(expected), warnings)
        assertEquals(emptyList(), webSocket.messages)
    }

    @Test
    fun `connects to the gateway with the serverhost ID and the network credentials`() {
        val gateway = startServer()
        gateway.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        val tunnelClient = tunnelClient(gatewayUrl = gateway.url("/base/").toString()) { chain ->
            response(chain.request(), 200, "unused")
        }

        tunnelClient.start()
        val connect = gateway.takeRequest(10, TimeUnit.SECONDS)

        assertNotNull(connect)
        assertEquals("/base/v0/serverhost-gateway/connect?serverhost_id=serverhost", connect.path)
        assertEquals("network", connect.getHeader("X-Network-ID"))
        assertEquals("secret", connect.getHeader("X-Network-Secret"))
    }

    @Test
    fun `drops queued requests and connects again when the gateway closes the tunnel`() {
        val gateway = startServer()
        val closingGateway = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(request(id = "queued", path = "/files"))
                webSocket.close(GOING_AWAY, "gateway restarts")
            }
        }
        gateway.enqueue(MockResponse().withWebSocketUpgrade(closingGateway))
        gateway.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        val localCalls = AtomicInteger()
        val queue = QueueingExecutor()
        val tunnelClient = tunnelClient(
            gatewayUrl = gateway.url("/").toString(),
            executor = queue,
            reconnectDelay = RECONNECT_DELAY,
        ) { chain ->
            localCalls.incrementAndGet()
            response(chain.request(), 200, "unused")
        }

        tunnelClient.start()
        val firstConnect = gateway.takeRequest(10, TimeUnit.SECONDS)
        val reconnect = gateway.takeRequest(RECONNECT_WAIT_SECONDS, TimeUnit.SECONDS)
        queue.runAll()

        assertNotNull(firstConnect)
        assertNotNull(reconnect)
        assertEquals(0, localCalls.get())
    }

    @Test
    fun `connects again when connecting to the gateway fails`() {
        val gateway = startServer()
        gateway.enqueue(MockResponse().setResponseCode(503))
        gateway.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        val tunnelClient = tunnelClient(
            gatewayUrl = gateway.url("/").toString(),
            reconnectDelay = RECONNECT_DELAY,
        ) { chain ->
            response(chain.request(), 200, "unused")
        }

        tunnelClient.start()
        val failedConnect = gateway.takeRequest(10, TimeUnit.SECONDS)
        val reconnect = gateway.takeRequest(RECONNECT_WAIT_SECONDS, TimeUnit.SECONDS)

        assertNotNull(failedConnect)
        assertNotNull(reconnect)
    }

    private fun startServer(): MockWebServer {
        val server = MockWebServer()
        server.start()
        servers += server
        return server
    }

    // A tunnel client that runs forwarded requests on the calling thread, unless [executor] is given.
    private fun tunnelClient(
        gatewayUrl: String = "http://gateway.test",
        localBaseUrl: String = "http://local.test",
        localClient: OkHttpClient,
        executor: Executor = Executor { task -> task.run() },
        maxResponseBodyBytes: Long = 10L * 1024 * 1024,
        maxTunnelMessageBytes: Long = 15L * 1024 * 1024,
        answerStartTimeout: Duration = 130.seconds,
        reconnectDelay: Duration = 5.seconds,
    ): ServerhostGatewayTunnelClient = ServerhostGatewayTunnelClient(
        gatewayUrl = gatewayUrl,
        localBaseUrl = localBaseUrl,
        networkId = "network",
        networkSecret = "secret",
        serverhostId = "serverhost",
        gatewayClient = OkHttpClient(),
        localClient = localClient,
        maxResponseBodyBytes = maxResponseBodyBytes,
        maxTunnelMessageBytes = maxTunnelMessageBytes,
        requestExecutor = executor,
        answerStartTimeout = answerStartTimeout,
        reconnectDelay = reconnectDelay,
    )

    // A tunnel client whose file browser is [fileBrowser].
    private fun tunnelClient(
        gatewayUrl: String = "http://gateway.test",
        executor: Executor = Executor { task -> task.run() },
        maxResponseBodyBytes: Long = 10L * 1024 * 1024,
        maxTunnelMessageBytes: Long = 15L * 1024 * 1024,
        reconnectDelay: Duration = 5.seconds,
        fileBrowser: Interceptor,
    ): ServerhostGatewayTunnelClient = tunnelClient(
        gatewayUrl = gatewayUrl,
        localClient = OkHttpClient.Builder().addInterceptor(fileBrowser).build(),
        executor = executor,
        maxResponseBodyBytes = maxResponseBodyBytes,
        maxTunnelMessageBytes = maxTunnelMessageBytes,
        reconnectDelay = reconnectDelay,
    )

    private fun request(
        id: String,
        method: String = "GET",
        path: String,
        headers: Map<String, List<String>> = emptyMap(),
        body: String? = null,
        streamResponse: Boolean = false,
    ): String {
        val request = TunnelRequest(id, method, path, headers, body, streamResponse)
        return Json.encodeToString(request)
    }

    private fun response(request: Request, code: Int, body: String): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("OK")
        .body(body.toResponseBody("text/plain".toMediaType()))
        .build()

    private fun base64(text: String): String = Base64.getEncoder().encodeToString(text.toByteArray())

    private fun decodeBody(frame: TunnelResponse): String = String(Base64.getDecoder().decode(frame.body))

    private fun decodeFrame(message: String): TunnelResponse = Json.decodeFromString<TunnelResponse>(message)

    private fun joinBodies(frames: List<TunnelResponse>): ByteArray {
        val joined = ByteArrayOutputStream()
        for (frame in frames) {
            joined.write(Base64.getDecoder().decode(frame.body))
        }
        return joined.toByteArray()
    }

    private fun RecordingWebSocket.frames(): List<TunnelResponse> = messages.map { message -> decodeFrame(message) }

    /** Holds the tasks it gets until [runAll], so a test can act while a request is queued. */
    private class QueueingExecutor : Executor {
        private val tasks = Collections.synchronizedList(mutableListOf<Runnable>())

        override fun execute(command: Runnable) {
            tasks += command
        }

        fun runAll() {
            val queued = tasks.toList()
            tasks.clear()
            for (task in queued) {
                task.run()
            }
        }
    }

    private class RecordingWebSocket(rejectFirstMessage: Boolean = false) : WebSocket {
        val messages: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val rejectNextMessage = AtomicBoolean(rejectFirstMessage)

        override fun request(): Request = Request.Builder().url("ws://gateway.test/tunnel").build()

        override fun queueSize(): Long = 0

        override fun send(text: String): Boolean {
            if (rejectNextMessage.getAndSet(false)) {
                return false
            }
            messages += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = send(bytes.utf8())

        override fun close(code: Int, reason: String?): Boolean = true

        override fun cancel() = Unit
    }

    private companion object {
        const val GOING_AWAY = 1001

        // Short, so the reconnect tests don't wait out the 5 seconds of production.
        val RECONNECT_DELAY = 50.milliseconds
        const val RECONNECT_WAIT_SECONDS = 10L

        // Short, so the timeout tests don't wait out 130 seconds; the delays of the file browser's answers in those
        // tests are a few times longer, so that a loaded machine doesn't change which of the two ends first.
        val ANSWER_START_TIMEOUT = 300.milliseconds
    }
}
