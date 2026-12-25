package app.simplecloud.serverhost.runtime.rest.gateway

import kotlinx.serialization.Serializable

/**
 * One JSON text message from the serverhost gateway over the tunnel's websocket. It is one of two things:
 *
 * - A request to forward to the local file browser: [method], [path] (which must start with `/`), [headers] and the
 *   base64-encoded [body]. The answer is one [TunnelResponse] with the same [id], or a stream of them if
 *   [streamResponse] is set.
 * - With [cancel] set, the cancellation of the request with the same [id], whether it is still queued or already
 *   running. The gateway sends one only for a streamed request whose answer has started, when it stops waiting for
 *   the next frame or its own client went away.
 *
 * A request gets no answer when it is cancelled before it is answered, when a request with the same [id] is still
 * queued or running (it is dropped), and when its answer doesn't start in time, after the gateway has answered it with
 * 504 itself. A message without an [id] is logged and dropped.
 */
@Serializable
data class TunnelRequest(
    val id: String,
    val method: String = "",
    val path: String = "",
    val headers: Map<String, List<String>> = emptyMap(),
    val body: String? = null,
    val streamResponse: Boolean = false,
    val cancel: Boolean = false,
)
