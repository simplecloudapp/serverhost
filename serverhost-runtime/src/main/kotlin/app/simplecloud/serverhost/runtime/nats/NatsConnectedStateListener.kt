package app.simplecloud.serverhost.runtime.nats

import io.nats.client.Connection
import io.nats.client.ConnectionListener
import org.apache.logging.log4j.LogManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * Listens to every connection [NatsFailoverConnectionManager] opens and tells callbacks whether the current one,
 * which the manager holds in [currentConnection], is connected. It exists apart from the manager because it ignores
 * the events of connections that aren't current. A connection attempt that fails closes its connection, which then
 * reports DISCONNECTED and CLOSED: at the first connect, and for each failed attempt of a forced reconnect, which
 * retries every 2 s. Such a connection never becomes current, so its events say nothing about the connection the
 * runtime uses; at the first connect they would tell the callbacks that NATS is disconnected before it ever connected.
 */
internal class NatsConnectedStateListener(
    private val currentConnection: AtomicReference<Connection?>,
) : ConnectionListener {

    // Held while a state change is reported and while a callback is added and told the current state, so that every
    // callback sees every change exactly once.
    private val callbackLock = Object()
    private val callbacks = CopyOnWriteArrayList<(connected: Boolean) -> Unit>()
    private val lastReportedConnected = AtomicReference<Boolean?>(null)

    /** Runs [callback] on every change, and right away with the current state if one has been reported. */
    fun addCallback(callback: (connected: Boolean) -> Unit) {
        synchronized(callbackLock) {
            callbacks.add(callback)
            val connected = lastReportedConnected.get()
            if (connected != null) {
                runCallback(callback, connected)
            }
        }
    }

    /**
     * jnats reports events on each connection's callback executor, so a new connection's CONNECTED can arrive before
     * the manager made it the current connection. CONNECTED is always handled, as a replaced connection never reports
     * it again (it reports RECONNECTED); every other event is handled only for the current connection.
     */
    override fun connectionEvent(connection: Connection, type: ConnectionListener.Events) {
        val fromCurrentConnection = connection === currentConnection.get()
        when {
            type == ConnectionListener.Events.CONNECTED -> reportConnected(connection, type)
            !fromCurrentConnection -> logger.debug("Ignoring {} of a NATS connection that isn't current", type.name)
            type == ConnectionListener.Events.RECONNECTED -> reportConnected(connection, type)
            type == ConnectionListener.Events.DISCONNECTED -> reportDisconnected(type)
            type == ConnectionListener.Events.CLOSED -> reportDisconnected(type)
            else -> Unit
        }
    }

    private fun reportConnected(connection: Connection, type: ConnectionListener.Events) {
        logger.info("NATS connection {} ({})", type.name, connection.connectedUrl)
        notifyIfChanged(connected = true)
    }

    private fun reportDisconnected(type: ConnectionListener.Events) {
        logger.warn("NATS connection {}", type.name)
        notifyIfChanged(connected = false)
    }

    private fun notifyIfChanged(connected: Boolean) {
        synchronized(callbackLock) {
            val previouslyConnected = lastReportedConnected.getAndSet(connected)
            if (previouslyConnected == connected) {
                return
            }
            for (callback in callbacks) {
                runCallback(callback, connected)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // a failing callback must not stop the others
    private fun runCallback(callback: (Boolean) -> Unit, connected: Boolean) {
        try {
            callback(connected)
        } catch (e: Exception) {
            logger.error("NATS connection state callback failed", e)
        }
    }

    private companion object {
        // Log lines name an event (CONNECTED), as its toString() is jnats' description ("nats: connection opened").
        private val logger = LogManager.getLogger(NatsConnectedStateListener::class.java)
    }
}
