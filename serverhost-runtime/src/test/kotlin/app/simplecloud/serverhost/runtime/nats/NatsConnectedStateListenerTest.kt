package app.simplecloud.serverhost.runtime.nats

import app.simplecloud.serverhost.runtime.test.createNoopNatsConnection
import io.nats.client.Connection
import io.nats.client.ConnectionListener.Events
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals

class NatsConnectedStateListenerTest {

    // A connection attempt that fails closes its connection, which reports DISCONNECTED and CLOSED although it never
    // became current: at the first connect and while a forced reconnect retries.
    @Test
    fun `ignores the events of failed connection attempts at the first connect and in a forced reconnect`() {
        val currentConnection = AtomicReference<Connection?>(null)
        val listener = NatsConnectedStateListener(currentConnection)
        val reportedStates = CopyOnWriteArrayList<Boolean>()
        listener.addCallback { connected -> reportedStates += connected }
        val failedFirstAttempt = createNoopNatsConnection()
        val firstConnection = createNoopNatsConnection()
        val failedReconnectAttempt = createNoopNatsConnection()
        val secondConnection = createNoopNatsConnection()

        listener.connectionEvent(failedFirstAttempt, Events.DISCONNECTED)
        listener.connectionEvent(failedFirstAttempt, Events.CLOSED)
        listener.connectionEvent(firstConnection, Events.CONNECTED)
        currentConnection.set(firstConnection)
        listener.connectionEvent(firstConnection, Events.DISCONNECTED)
        listener.connectionEvent(firstConnection, Events.CLOSED)
        listener.connectionEvent(failedReconnectAttempt, Events.DISCONNECTED)
        listener.connectionEvent(failedReconnectAttempt, Events.CLOSED)
        listener.connectionEvent(secondConnection, Events.CONNECTED)
        currentConnection.set(secondConnection)

        assertEquals(listOf(true, false, true), reportedStates)
    }

    @Test
    fun `reports each change of the current connection once`() {
        val firstConnection = createNoopNatsConnection()
        val currentConnection = AtomicReference<Connection?>(firstConnection)
        val listener = NatsConnectedStateListener(currentConnection)
        val reportedStates = CopyOnWriteArrayList<Boolean>()
        listener.addCallback { connected -> reportedStates += connected }

        listener.connectionEvent(firstConnection, Events.CONNECTED)
        listener.connectionEvent(firstConnection, Events.DISCONNECTED)
        listener.connectionEvent(firstConnection, Events.CLOSED)
        listener.connectionEvent(firstConnection, Events.RECONNECTED)

        assertEquals(listOf(true, false, true), reportedStates)
    }

    @Test
    fun `tells a callback added later the current state`() {
        val connection = createNoopNatsConnection()
        val listener = NatsConnectedStateListener(AtomicReference(connection))
        val reportedStates = CopyOnWriteArrayList<Boolean>()
        listener.connectionEvent(connection, Events.CONNECTED)

        listener.addCallback { connected -> reportedStates += connected }

        assertEquals(listOf(true), reportedStates)
    }

    @Test
    fun `logs each state of the current connection by its name`() {
        val url = "nats://nats.example:4222"
        val connection = connectionTo(url)
        val listener = NatsConnectedStateListener(AtomicReference(connection))

        val messages = recordLogMessages {
            listener.connectionEvent(connection, Events.CONNECTED)
            listener.connectionEvent(connection, Events.DISCONNECTED)
            listener.connectionEvent(connection, Events.RECONNECTED)
            listener.connectionEvent(connection, Events.CLOSED)
        }

        val expected = listOf(
            "NATS connection CONNECTED ($url)",
            "NATS connection DISCONNECTED",
            "NATS connection RECONNECTED ($url)",
            "NATS connection CLOSED",
        )
        assertEquals(expected, messages)
    }

    // A connection whose connectedUrl is [url].
    private fun connectionTo(url: String): Connection {
        val handler = InvocationHandler { _, method, _ ->
            when (method.name) {
                "getConnectedUrl" -> url
                else -> null
            }
        }
        return Proxy.newProxyInstance(
            Connection::class.java.classLoader,
            arrayOf(Connection::class.java),
            handler,
        ) as Connection
    }

    // The messages the listener logs while [block] runs.
    private fun recordLogMessages(block: () -> Unit): List<String> {
        val logger = LogManager.getLogger(NatsConnectedStateListener::class.java) as Logger
        val appender = MessageAppender()
        appender.start()
        logger.addAppender(appender)
        try {
            block()
        } finally {
            logger.removeAppender(appender)
            appender.stop()
        }
        return appender.messages.toList()
    }

    private class MessageAppender : AbstractAppender("messages", null, null, true, Property.EMPTY_ARRAY) {
        val messages = CopyOnWriteArrayList<String>()

        override fun append(event: LogEvent) {
            messages += event.message.formattedMessage
        }
    }
}
