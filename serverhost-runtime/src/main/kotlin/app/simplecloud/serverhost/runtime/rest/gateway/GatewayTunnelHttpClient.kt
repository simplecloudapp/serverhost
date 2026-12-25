package app.simplecloud.serverhost.runtime.rest.gateway

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

private const val PING_INTERVAL_SECONDS = 20L

/** The client for the tunnel's websocket to the serverhost gateway. Its pings detect a dead connection. */
internal fun gatewayTunnelHttpClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .pingInterval(PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .build()
}

/**
 * The client for the calls the tunnel forwards to the local file browser. It has no read timeout: compressing, moving
 * or deleting many files can take minutes before the file browser answers, and a read timeout would turn that into a
 * 502. A call ends when the file browser answers or when the tunnel closes, and when its answer hasn't started in
 * time; a streamed call also when the gateway cancels it (see [ServerhostGatewayTunnelClient]).
 */
internal fun localFileBrowserHttpClient(): OkHttpClient {
    return OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.SECONDS)
        .build()
}
