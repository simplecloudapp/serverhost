package app.simplecloud.serverhost.runtime.nats

import io.nats.client.Connection
import io.nats.client.ConnectionListener
import io.nats.client.ErrorListener
import io.nats.client.Nats
import io.nats.client.Options
import kotlinx.coroutines.delay
import org.apache.logging.log4j.LogManager
import kotlin.time.Duration

/**
 * Opens the connections of [NatsFailoverConnectionManager]: each one with the network's credentials and inbox prefix,
 * reconnecting by itself without end, and reporting to the given listeners. It is a class of its own so that the first
 * connect and a forced reconnect open connections in one place, with one retry loop, and the manager doesn't hold the
 * credentials.
 */
internal class NatsConnector(
    private val natsUrl: String,
    private val networkId: String,
    private val networkSecret: String,
    private val errorListener: ErrorListener,
    private val connectionListener: ConnectionListener,
) {

    /**
     * Connects to NATS, retrying after each of [retryDelays] in turn until a connection is established. Each failed
     * attempt logs one warning with its reason and the delay.
     *
     * @param retryDelays must not end
     */
    @Suppress("TooGenericExceptionCaught") // every failed attempt is retried, whatever the cause
    suspend fun connectRetrying(retryDelays: Iterator<Duration>): Connection {
        while (true) {
            try {
                return connect()
            } catch (e: Exception) {
                val retryDelay = retryDelays.next()
                logger.warn("Failed to connect to NATS ({}); retrying in {}", e.message, retryDelay)
                delay(retryDelay)
            }
        }
    }

    private fun connect(): Connection {
        val options = Options.builder()
            .server(natsUrl)
            .userInfo(networkId, networkSecret)
            .inboxPrefix("$networkId._INBOX")
            .maxReconnects(-1)
            .errorListener(errorListener)
            .connectionListener(connectionListener)
            .build()
        return Nats.connect(options)
    }

    private companion object {
        private val logger = LogManager.getLogger(NatsConnector::class.java)
    }
}
