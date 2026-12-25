package app.simplecloud.serverhost.runtime.rest.gateway

import kotlinx.serialization.Serializable

/**
 * One JSON text message to the serverhost gateway: an answer, or part of an answer, to the [TunnelRequest] with [id].
 * Bodies are base64-encoded.
 *
 * - A buffered answer is one message with the local [status], [headers] and [body]. If the local call failed, its
 *   [status] is 502 and [error] says why; if the body was too large for the tunnel, its [status] is 413.
 * - A streamed answer has [stream] set on every message. The first one carries the [status] and [headers]. Each
 *   following one carries a chunk of the [body] and has [status] 0, which marks a body frame. The last one has [end]
 *   set; it carries an [error] if the body broke off (with [status] 0), or if the answer failed before its first
 *   message was sent (with [status] 502).
 */
@Serializable
data class TunnelResponse(
    val id: String,
    val status: Int,
    val headers: Map<String, List<String>> = emptyMap(),
    val body: String? = null,
    val error: String? = null,
    val stream: Boolean = false,
    val end: Boolean = false,
)
