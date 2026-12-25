package app.simplecloud.serverhost.runtime.rest.gateway

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSource
import okio.ByteString
import org.apache.logging.log4j.LogManager
import java.nio.charset.StandardCharsets
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The tunnel through which the serverhost gateway at [gatewayUrl] reaches the local file browser at [localBaseUrl]:
 * the serverhost opens a websocket to the gateway, the gateway sends requests over it, and the serverhost forwards
 * each request to the file browser and sends the answer back. The messages are [TunnelRequest] and [TunnelResponse].
 * When the websocket closes or fails, the serverhost cancels the forwarded requests and connects again.
 *
 * @param gatewayClient opens the websocket; see [gatewayTunnelHttpClient]
 * @param localClient calls the file browser; see [localFileBrowserHttpClient]
 * @param requestExecutor runs the forwarded requests, which block a thread until the file browser answered
 * @param answerStartTimeout how long a request may wait for a worker and the file browser's answer to start; see
 * [queueWithAnswerStartLimit]
 * @param reconnectDelay how long the serverhost waits before it connects again after the websocket closed or failed
 */
class ServerhostGatewayTunnelClient(
    private val gatewayUrl: String,
    private val localBaseUrl: String,
    private val networkId: String,
    private val networkSecret: String,
    private val serverhostId: String,
    private val gatewayClient: OkHttpClient,
    private val localClient: OkHttpClient,
    private val maxResponseBodyBytes: Long = DEFAULT_MAX_RESPONSE_BODY_BYTES,
    private val maxTunnelMessageBytes: Long = DEFAULT_MAX_TUNNEL_MESSAGE_BYTES,
    private val requestExecutor: Executor = newRequestExecutor(),
    private val answerStartTimeout: Duration = DEFAULT_ANSWER_START_TIMEOUT,
    private val reconnectDelay: Duration = DEFAULT_RECONNECT_DELAY,
) {
    private val logger = LogManager.getLogger(ServerhostGatewayTunnelClient::class.java)
    private val reconnectExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "serverhost-gateway-reconnect").apply { isDaemon = true }
    }
    private val reconnectScheduled = AtomicBoolean(false)
    private val answerStartTimer = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "serverhost-gateway-answer-timeout").apply { isDaemon = true }
    }

    // The calls of the requests that are queued or running, by request ID, so that a cancel reaches both.
    private val activeCalls = ConcurrentHashMap<String, Call>()

    init {
        require(maxResponseBodyBytes > 0) { "maxResponseBodyBytes must be positive" }
        require(maxTunnelMessageBytes > 0) { "maxTunnelMessageBytes must be positive" }
    }

    fun start() {
        val connectUrl = connectUrl()
        val request = Request.Builder()
            .url(connectUrl)
            .header(NETWORK_ID_HEADER, networkId)
            .header(NETWORK_SECRET_HEADER, networkSecret)
            .build()

        gatewayClient.newWebSocket(request, Listener())
        logger.info("Connecting serverhost gateway tunnel to {}", connectUrl)
    }

    /** Handles one message of the gateway: forwards a request, or cancels the one it names. */
    internal fun handleMessage(webSocket: WebSocket, text: String) {
        val tunnelRequest = try {
            tunnelJson.decodeFromString<TunnelRequest>(text)
        } catch (error: SerializationException) {
            // The error's message quotes part of the message, which can hold the user's Authorization header.
            val requestId = findRequestId(text) ?: "unknown"
            val errorType = error.javaClass.simpleName
            logger.warn("Dropped an invalid serverhost gateway message (request {}): {}", requestId, errorType)
            return
        }
        when {
            tunnelRequest.cancel -> cancelRequest(tunnelRequest.id)
            else -> queueRequest(webSocket, tunnelRequest)
        }
    }

    // The `id` of [text] if it is a JSON object with a string `id`, so that a dropped request can be traced.
    private fun findRequestId(text: String): String? {
        val message = try {
            tunnelJson.parseToJsonElement(text)
        } catch (_: SerializationException) {
            return null
        }
        val id = when (message) {
            is JsonObject -> message["id"]
            else -> null
        }
        return when {
            id is JsonPrimitive && id.isString -> id.content
            else -> null
        }
    }

    private fun cancelRequest(id: String) {
        val call = activeCalls[id]
        if (call != null) {
            call.cancel()
        }
    }

    // The call is created and registered right away, so that a cancel reaches the request while it is still queued.
    private fun queueRequest(webSocket: WebSocket, request: TunnelRequest) {
        try {
            val call = createLocalCall(request)
            registerAndQueue(webSocket, request, call)
        } catch (error: IllegalArgumentException) {
            logger.warn("Invalid serverhost gateway request {}: {}", request.id, error.message)
            val failure = gatewayFailure(request.id, error)
            requestExecutor.execute { sendResponse(webSocket, request, failure) }
        }
    }

    // A second request with the ID of an active one can't be answered without mixing up the two, so it is dropped.
    private fun registerAndQueue(webSocket: WebSocket, request: TunnelRequest, call: Call) {
        val activeCall = activeCalls.putIfAbsent(request.id, call)
        when (activeCall) {
            null -> queueWithAnswerStartLimit(webSocket, request, call)
            else -> logger.warn("Dropped a serverhost gateway request with the ID of an active one: {}", request.id)
        }
    }

    /**
     * Queues [call] for a worker and cancels it if its answer hasn't started [answerStartTimeout] after now.
     *
     * The gateway waits 120 s from sending a request for the start of its answer
     * (`SERVERHOST_GATEWAY_REQUEST_TIMEOUT`), then answers 504 itself without cancelling the request. So the limit
     * counts from here, while the request may still wait for a worker (four by default): a request whose limit passed
     * while it waited is never forwarded, as a worker skips a cancelled call, and one that is running ends. Without it,
     * a few calls that hang would hold every worker, and a request the gateway already answered with 504, such as a
     * delete, could still run later. The default ends a call shortly after the gateway stopped waiting, so no answer it
     * still waits for is cut off; a running operation of the file browser goes on. A buffered answer is one message, so
     * its limit covers the whole call. Once a streamed answer has started, the gateway cancels it when its client goes
     * away or the next frame takes too long.
     */
    private fun queueWithAnswerStartLimit(webSocket: WebSocket, request: TunnelRequest, call: Call) {
        val answerStartLimit = answerStartTimer.schedule(
            { cancelUnansweredCall(request, call) },
            answerStartTimeout.inWholeMilliseconds,
            TimeUnit.MILLISECONDS,
        )
        requestExecutor.execute { forwardLocalRequest(webSocket, request, call, answerStartLimit) }
    }

    private fun forwardLocalRequest(
        webSocket: WebSocket,
        request: TunnelRequest,
        call: Call,
        answerStartLimit: ScheduledFuture<*>,
    ) {
        try {
            when {
                call.isCanceled() -> logCancelled(request)
                request.streamResponse -> forwardStreamingRequest(webSocket, request, call, answerStartLimit)
                else -> forwardBufferedRequest(webSocket, request, call, answerStartLimit)
            }
        } finally {
            answerStartLimit.cancel(false)
            activeCalls.remove(request.id, call)
        }
    }

    @Suppress("TooGenericExceptionCaught") // whatever fails, the gateway gets a 502 instead of waiting for an answer
    private fun forwardBufferedRequest(
        webSocket: WebSocket,
        request: TunnelRequest,
        call: Call,
        answerStartLimit: ScheduledFuture<*>,
    ) {
        val response = try {
            executeBufferedLocalRequest(request, call)
        } catch (error: Exception) {
            logger.warn("Serverhost gateway request failed: {}", error.message)
            gatewayFailure(request.id, error)
        }
        answerStartLimit.cancel(false)
        when {
            call.isCanceled() -> logCancelled(request)
            else -> sendResponse(webSocket, request, response)
        }
    }

    private fun executeBufferedLocalRequest(request: TunnelRequest, call: Call): TunnelResponse {
        call.execute().use { response ->
            val responseBody = response.body
            // Null if the body is larger than maxResponseBodyBytes.
            val responseBytes = when (responseBody) {
                null -> ByteArray(0)
                else -> readResponseBody(responseBody)
            }
            return when (responseBytes) {
                null -> responseTooLarge(request.id)

                else -> TunnelResponse(
                    id = request.id,
                    status = response.code,
                    headers = response.headers.toMultimap(),
                    body = Base64.getEncoder().encodeToString(responseBytes),
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // whatever fails, the gateway gets the end of the stream with the error
    private fun forwardStreamingRequest(
        webSocket: WebSocket,
        request: TunnelRequest,
        call: Call,
        answerStartLimit: ScheduledFuture<*>,
    ) {
        try {
            val answer = call.execute()
            answerStartLimit.cancel(false)
            answer.use { response ->
                val start = TunnelResponse(
                    id = request.id,
                    status = response.code,
                    headers = response.headers.toMultimap(),
                    stream = true,
                )
                sendStreamingFrame(webSocket, start)
                streamResponseBody(webSocket, request, call, response)
            }
        } catch (error: Exception) {
            reportStreamingFailure(webSocket, request, call, error, status = 502)
        }
    }

    // A call that is cancelled already, by the gateway or because the tunnel closed, needs no second cancel.
    private fun cancelUnansweredCall(request: TunnelRequest, call: Call) {
        if (call.isCanceled()) {
            return
        }
        logger.warn(
            "Serverhost gateway request {} got no answer within {}; cancelling it",
            request.id,
            answerStartTimeout,
        )
        call.cancel()
    }

    @Suppress("TooGenericExceptionCaught") // whatever fails, the gateway gets the end of the stream with the error
    private fun streamResponseBody(webSocket: WebSocket, request: TunnelRequest, call: Call, response: Response) {
        try {
            val source = response.body?.source()
            if (source != null) {
                sendBodyFrames(webSocket, request, source)
            }
            val end = TunnelResponse(id = request.id, status = 0, stream = true, end = true)
            sendStreamingFrame(webSocket, end)
        } catch (error: Exception) {
            reportStreamingFailure(webSocket, request, call, error, status = 0)
        }
    }

    private fun sendBodyFrames(webSocket: WebSocket, request: TunnelRequest, source: BufferedSource) {
        val buffer = Buffer()
        do {
            val bytesRead = source.read(buffer, RESPONSE_STREAM_CHUNK_BYTES)
            val endOfBody = bytesRead == -1L
            if (!endOfBody) {
                val chunk = buffer.readByteArray(bytesRead)
                val frame = TunnelResponse(
                    id = request.id,
                    status = 0,
                    body = Base64.getEncoder().encodeToString(chunk),
                    stream = true,
                )
                sendStreamingFrame(webSocket, frame)
            }
        } while (!endOfBody)
    }

    private fun reportStreamingFailure(
        webSocket: WebSocket,
        request: TunnelRequest,
        call: Call,
        error: Exception,
        status: Int,
    ) {
        when {
            call.isCanceled() -> logCancelled(request)
            else -> sendStreamingFailure(webSocket, request, error, status)
        }
    }

    @Suppress("TooGenericExceptionCaught") // the stream is already broken; the gateway's own timeout ends it
    private fun sendStreamingFailure(webSocket: WebSocket, request: TunnelRequest, error: Exception, status: Int) {
        logger.warn("Serverhost gateway streaming request failed: {}", error.message)
        val end = TunnelResponse(
            id = request.id,
            status = status,
            error = error.message ?: "Request failed",
            stream = true,
            end = true,
        )
        try {
            sendStreamingFrame(webSocket, end)
        } catch (sendError: Exception) {
            logger.warn("Could not send the end of serverhost gateway stream {}: {}", request.id, sendError.message)
        }
    }

    private fun logCancelled(request: TunnelRequest) {
        logger.debug(
            "Serverhost gateway request cancelled: id={} method={} path={}",
            request.id,
            request.method,
            request.path,
        )
    }

    private fun sendResponse(webSocket: WebSocket, request: TunnelRequest, response: TunnelResponse) {
        val responseJson = encodeResponseForTunnel(request, response)
        if (!sendWithBackpressure(webSocket, responseJson)) {
            logger.warn(
                "Serverhost gateway response could not be queued: id={} method={} path={}",
                request.id,
                request.method,
                request.path,
            )
        }
    }

    private fun sendStreamingFrame(webSocket: WebSocket, response: TunnelResponse) {
        val responseJson = tunnelJson.encodeToString(response)
        val responseBytes = responseJson.toByteArray(StandardCharsets.UTF_8).size
        check(responseBytes <= maxTunnelMessageBytes) { "Streaming response frame exceeded tunnel message limit" }
        check(sendWithBackpressure(webSocket, responseJson)) { "Streaming response frame could not be queued" }
    }

    private fun sendWithBackpressure(webSocket: WebSocket, message: String): Boolean {
        val messageBytes = message.toByteArray(StandardCharsets.UTF_8).size.toLong()
        if (messageBytes > MAX_WEBSOCKET_QUEUE_BYTES) {
            return false
        }
        val queueLimit = minOf(
            MAX_QUEUED_TUNNEL_BYTES,
            MAX_WEBSOCKET_QUEUE_BYTES - messageBytes,
        )
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TUNNEL_BACKPRESSURE_TIMEOUT_MILLIS)
        while (webSocket.queueSize() > queueLimit) {
            if (System.nanoTime() >= deadline) {
                return false
            }
            try {
                Thread.sleep(TUNNEL_BACKPRESSURE_POLL_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return webSocket.send(message)
    }

    // Queued calls are cancelled too, so their workers skip them.
    private fun cancelActiveCalls() {
        for (call in activeCalls.values) {
            call.cancel()
        }
    }

    // A response larger than one tunnel message is replaced by a 413.
    private fun encodeResponseForTunnel(request: TunnelRequest, response: TunnelResponse): String {
        val responseJson = tunnelJson.encodeToString(response)
        val responseBytes = responseJson.toByteArray(StandardCharsets.UTF_8).size
        if (responseBytes <= maxTunnelMessageBytes) {
            return responseJson
        }

        logger.warn(
            "Serverhost gateway response exceeded tunnel message limit: id={} method={} path={} bytes={} max_bytes={}",
            request.id,
            request.method,
            request.path,
            responseBytes,
            maxTunnelMessageBytes,
        )
        return tunnelJson.encodeToString(responseTooLarge(request.id))
    }

    private fun readResponseBody(responseBody: ResponseBody): ByteArray? {
        val contentLength = responseBody.contentLength()
        if (contentLength > maxResponseBodyBytes) {
            return null
        }

        val source = responseBody.source()
        val buffer = Buffer()
        while (true) {
            val read = source.read(buffer, RESPONSE_READ_CHUNK_BYTES)
            if (read == -1L) {
                break
            }
            if (buffer.size > maxResponseBodyBytes) {
                return null
            }
        }
        return buffer.readByteArray()
    }

    private fun responseTooLarge(id: String): TunnelResponse {
        val body = "serverhost gateway response body is too large".toByteArray(StandardCharsets.UTF_8)
        return TunnelResponse(
            id = id,
            status = 413,
            headers = mapOf("Content-Type" to listOf("text/plain; charset=utf-8")),
            body = Base64.getEncoder().encodeToString(body),
        )
    }

    private fun gatewayFailure(id: String, error: Throwable): TunnelResponse {
        return TunnelResponse(
            id = id,
            status = 502,
            error = error.message ?: "Request failed",
        )
    }

    /** Throws an IllegalArgumentException if the request can't be turned into a call of the file browser. */
    private fun createLocalCall(request: TunnelRequest): Call {
        require(request.path.startsWith("/")) { "Tunnel request path must start with /" }

        val bodyBytes = when {
            request.body != null && request.body.isNotBlank() -> Base64.getDecoder().decode(request.body)
            else -> ByteArray(0)
        }

        val contentType = request.headers["Content-Type"]?.firstOrNull()?.toMediaTypeOrNull()
        val requestBody = when {
            allowsBody(request.method) -> bodyBytes.toRequestBody(contentType)
            else -> null
        }
        val url = "${localBaseUrl.trimEnd('/')}${request.path}"

        val localRequest = Request.Builder()
            .url(url)
            .method(request.method, requestBody)
            .headers(toOkHttpHeaders(request.headers))
            .build()
        return localClient.newCall(localRequest)
    }

    private fun allowsBody(method: String): Boolean {
        return method.equals("POST", ignoreCase = true) ||
            method.equals("PUT", ignoreCase = true) ||
            method.equals("PATCH", ignoreCase = true) ||
            method.equals("DELETE", ignoreCase = true)
    }

    private fun toOkHttpHeaders(headers: Map<String, List<String>>): Headers {
        val builder = Headers.Builder()
        for ((name, values) in headers) {
            if (name.equals("Host", ignoreCase = true) || name.equals("Content-Length", ignoreCase = true)) {
                continue
            }
            for (value in values) {
                builder.add(name, value)
            }
        }
        return builder.build()
    }

    // An http(s) URL: OkHttp opens the websocket with it and switches the protocol itself.
    private fun connectUrl(): HttpUrl {
        return gatewayUrl.trimEnd('/')
            .toHttpUrl()
            .newBuilder()
            .addPathSegments("v0/serverhost-gateway/connect")
            .addQueryParameter("serverhost_id", serverhostId)
            .build()
    }

    private fun scheduleReconnect() {
        if (!reconnectScheduled.compareAndSet(false, true)) {
            return
        }
        reconnectExecutor.schedule({
            reconnectScheduled.set(false)
            start()
        }, reconnectDelay.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            handleMessage(webSocket, text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            handleMessage(webSocket, bytes.utf8())
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            logger.info("Serverhost gateway tunnel connected")
        }

        // Answering the gateway's close completes the closing handshake; only then OkHttp calls onClosed.
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(NORMAL_CLOSURE_CODE, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            logger.info("Serverhost gateway tunnel closed: {} {}", code, reason)
            cancelActiveCalls()
            scheduleReconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            logger.warn("Serverhost gateway tunnel failed: {}", t.message)
            cancelActiveCalls()
            scheduleReconnect()
        }
    }

    companion object {
        private const val NETWORK_ID_HEADER = "X-Network-ID"
        private const val NETWORK_SECRET_HEADER = "X-Network-Secret"
        private const val NORMAL_CLOSURE_CODE = 1000
        private const val REQUEST_WORKERS = 4
        private const val RESPONSE_READ_CHUNK_BYTES = 8L * 1024L
        private const val RESPONSE_STREAM_CHUNK_BYTES = 256L * 1024L
        private const val DEFAULT_MAX_RESPONSE_BODY_BYTES = 10L * 1024L * 1024L
        private const val DEFAULT_MAX_TUNNEL_MESSAGE_BYTES = 15L * 1024L * 1024L
        private const val MAX_WEBSOCKET_QUEUE_BYTES = 16L * 1024L * 1024L
        private const val MAX_QUEUED_TUNNEL_BYTES = 4L * 1024L * 1024L
        private const val TUNNEL_BACKPRESSURE_TIMEOUT_MILLIS = 60_000L
        private const val TUNNEL_BACKPRESSURE_POLL_MILLIS = 10L

        // 10 s more than the gateway waits for an answer (SERVERHOST_GATEWAY_REQUEST_TIMEOUT=120s).
        private val DEFAULT_ANSWER_START_TIMEOUT = 130.seconds
        private val DEFAULT_RECONNECT_DELAY = 5.seconds

        // Defaults apply to missing fields and to nulls the gateway sends for them; responses carry every field
        // except nulls, as they did when Gson encoded them.
        private val tunnelJson = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
            explicitNulls = false
        }

        private fun newRequestExecutor(): Executor {
            val threadCounter = AtomicInteger()
            return Executors.newFixedThreadPool(REQUEST_WORKERS) { runnable ->
                val name = "serverhost-gateway-request-${threadCounter.incrementAndGet()}"
                Thread(runnable, name).apply { isDaemon = true }
            }
        }
    }
}
