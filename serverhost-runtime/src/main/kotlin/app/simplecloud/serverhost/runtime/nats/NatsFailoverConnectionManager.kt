package app.simplecloud.serverhost.runtime.nats

import app.simplecloud.serverhost.runtime.createRetryDelays
import io.nats.client.Connection
import io.nats.client.ErrorListener
import io.nats.client.Message
import io.nats.client.Options
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toKotlinDuration

/**
 * Owns the serverhost's NATS connection. jnats reconnects a connection by itself; when a connection is closed, or
 * stays disconnected for [failoverReconnectAfter], this manager closes it and connects a new one. It tells the runtime
 * about every new connection, so that subscriptions are registered on it, and about whether the current connection is
 * connected. As a [NatsSender] it sends on whichever connection is current.
 *
 * @param failoverReconnectAfter how long a connection may stay disconnected before it is replaced; zero disables the
 * replacement of a disconnected connection, and jnats keeps reconnecting it
 * @param dispatcher runs the connecting and the watching of the connection; it is a parameter only because detekt's
 * InjectDispatcher rule asks for one, and no caller passes it
 */
class NatsFailoverConnectionManager(
    private val natsUrl: String,
    networkId: String,
    networkSecret: String,
    errorListener: ErrorListener,
    private val failoverReconnectAfter: Duration,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : NatsSender {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val connectionRef = AtomicReference<Connection?>(null)
    private val connectedStateListener = NatsConnectedStateListener(connectionRef)
    private val connector = NatsConnector(natsUrl, networkId, networkSecret, errorListener, connectedStateListener)

    // Held while the connection is replaced and its callbacks run, and while a callback is added and run with the
    // current connection, so that every callback runs exactly once for every connection.
    private val connectionCallbackLock = Object()
    private val connectionCallbacks = CopyOnWriteArrayList<(Connection) -> Unit>()

    /**
     * Starts connecting and watching the connection in the background. Call once, right after construction.
     */
    fun start() {
        scope.launch {
            logger.info("Connecting to NATS at {}", natsUrl)
            val retryDelays = createRetryDelays()
            val firstConnection = connector.connectRetrying(retryDelays)
            installConnection(firstConnection)
            logger.info("Established the NATS connection")
            superviseConnection()
        }
    }

    override fun publish(subject: String, body: ByteArray) {
        val connection = requireEstablished(connectionRef.get())
        connection.publish(subject, body)
    }

    override fun request(subject: String, body: ByteArray): CompletableFuture<Message> {
        val connection = requireEstablished(connectionRef.get())
        return connection.request(subject, body)
    }

    /**
     * Runs [callback] with every new connection, and right away with the current one if there is one already.
     */
    fun addConnectionCallback(callback: (Connection) -> Unit) {
        synchronized(connectionCallbackLock) {
            connectionCallbacks.add(callback)
            val connection = connectionRef.get()
            if (connection != null) {
                runConnectionCallback(callback, connection)
            }
        }
    }

    /**
     * Runs [callback] whenever the current connection becomes connected or disconnected, and right away with the
     * current state if there is one; see [NatsConnectedStateListener].
     */
    fun addConnectedCallback(callback: (connected: Boolean) -> Unit) {
        connectedStateListener.addCallback(callback)
    }

    fun shutdown() {
        scope.cancel()
        val connection = connectionRef.get()
        if (connection != null) {
            closeConnection(connection)
        }
    }

    /**
     * Makes [connection] the current connection and runs the connection callbacks with it.
     */
    internal fun installConnection(connection: Connection) {
        synchronized(connectionCallbackLock) {
            connectionRef.set(connection)
            for (callback in connectionCallbacks) {
                runConnectionCallback(callback, connection)
            }
        }
    }

    private suspend fun superviseConnection() {
        val disconnectedSinceMillis = AtomicReference<Long?>(null)
        while (currentCoroutineContext().isActive) {
            delay(CHECK_INTERVAL)
            val connection = checkNotNull(connectionRef.get()) { "Supervising before the first connection" }
            val status = connection.status
            val disconnectedFor = measureDisconnectedTime(status, disconnectedSinceMillis)
            val replacementReason = findReplacementReason(status, disconnectedFor, failoverReconnectAfter)
            if (replacementReason != null) {
                disconnectedSinceMillis.set(null)
                replaceUnlessReconnected(connection, replacementReason)
            }
        }
    }

    /**
     * Replaces [connection] for [reason], unless jnats has reconnected it since its status was checked.
     */
    internal suspend fun replaceUnlessReconnected(connection: Connection, reason: String) {
        val status = connection.status
        when (status) {
            Connection.Status.CONNECTED -> logger.info("The NATS connection reconnected by itself; keeping it")
            else -> replaceConnection(connection, reason)
        }
    }

    // Closing the connection first stops jnats' own reconnect loop, so the connector's is the only one. Otherwise jnats
    // could reconnect it while the connector waits, and the new connection would then replace one that had recovered.
    // The connector retries as often as jnats did.
    private suspend fun replaceConnection(connection: Connection, reason: String) {
        logger.warn("Forcing a full NATS reconnect: {}", reason)
        closeConnection(connection)
        val retryDelays = generateSequence { FORCED_RECONNECT_RETRY_DELAY }.iterator()
        val newConnection = connector.connectRetrying(retryDelays)
        installConnection(newConnection)
        logger.info("Established a new NATS connection after the forced reconnect")
    }

    private companion object {
        private val CHECK_INTERVAL = 2.seconds

        // jnats' default wait between its own reconnect attempts (2 s), which the connector's options keep.
        private val FORCED_RECONNECT_RETRY_DELAY = Options.DEFAULT_RECONNECT_WAIT.toKotlinDuration()
    }
}

private val logger = LogManager.getLogger(NatsFailoverConnectionManager::class.java)

/**
 * Returns why a connection with [status], disconnected for [disconnectedFor], must be replaced, or null if it can
 * stay. A zero [failoverReconnectAfter] never replaces a disconnected connection.
 */
internal fun findReplacementReason(
    status: Connection.Status,
    disconnectedFor: Duration,
    failoverReconnectAfter: Duration,
): String? {
    val replacementEnabled = failoverReconnectAfter > Duration.ZERO
    val disconnectedTooLong = replacementEnabled && disconnectedFor >= failoverReconnectAfter
    return when {
        status == Connection.Status.CLOSED -> "the connection is CLOSED"
        disconnectedTooLong -> "the connection stayed $status for at least $failoverReconnectAfter"
        else -> null
    }
}

// Records in [disconnectedSinceMillis] since when the connection is disconnected and returns for how long.
private fun measureDisconnectedTime(
    status: Connection.Status,
    disconnectedSinceMillis: AtomicReference<Long?>,
): Duration {
    val nowMillis = System.currentTimeMillis()
    val disconnected = status == Connection.Status.RECONNECTING || status == Connection.Status.DISCONNECTED
    when {
        disconnected -> disconnectedSinceMillis.compareAndSet(null, nowMillis)
        else -> disconnectedSinceMillis.set(null)
    }
    val sinceMillis = disconnectedSinceMillis.get() ?: nowMillis
    return (nowMillis - sinceMillis).milliseconds
}

@Suppress("TooGenericExceptionCaught") // a failing callback must not stop the others or the connection handling
private fun runConnectionCallback(callback: (Connection) -> Unit, connection: Connection) {
    try {
        callback(connection)
    } catch (e: Exception) {
        logger.error("NATS connection callback failed", e)
    }
}

private fun closeConnection(connection: Connection) {
    try {
        connection.close()
    } catch (e: InterruptedException) {
        logger.debug("Interrupted while closing a NATS connection", e)
    }
}

private fun requireEstablished(connection: Connection?): Connection {
    return checkNotNull(connection) { "NATS connection is not established" }
}
