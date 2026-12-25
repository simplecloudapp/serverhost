package app.simplecloud.serverhost.runtime.nats

import app.simplecloud.serverhost.runtime.test.RecordedLogMessages
import app.simplecloud.serverhost.runtime.test.createNoopNatsConnection
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import io.nats.client.Connection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class NatsFailoverConnectionManagerTest {

    @Test
    fun `connects only after start and refuses to send before`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val manager = manager("nats://127.0.0.1:${server.localPort}")

            try {
                server.soTimeout = 1_000
                assertFailsWith<SocketTimeoutException> { server.accept() }
                val failure = assertFailsWith<IllegalStateException> { manager.publish("subject", ByteArray(0)) }
                assertEquals("NATS connection is not established", failure.message)

                manager.start()

                server.soTimeout = 10_000
                server.accept().close()
            } finally {
                manager.shutdown()
            }
        }
    }

    @Test
    fun `runs a connection callback with the current connection and every later one`() {
        val manager = manager("nats://127.0.0.1:4222")
        val firstConnection = createNoopNatsConnection()
        val secondConnection = createNoopNatsConnection()
        val seenConnections = CopyOnWriteArrayList<Connection>()

        manager.installConnection(firstConnection)
        manager.addConnectionCallback { connection -> seenConnections += connection }
        manager.installConnection(secondConnection)

        assertEquals(2, seenConnections.size)
        assertSame(firstConnection, seenConnections[0])
        assertSame(secondConnection, seenConnections[1])
    }

    // The first connection's callbacks hold the lock while they run, so a callback added meanwhile runs after them, once,
    // instead of right away and then again for the same connection.
    @Test
    fun `a callback added while the callbacks of the first connection run waits for them and runs once`() {
        val manager = manager("nats://127.0.0.1:4222")
        val connection = createNoopNatsConnection()
        val firstCallbackRunning = CountDownLatch(1)
        val releaseFirstCallback = CountDownLatch(1)
        val addedCallbackRuns = CopyOnWriteArrayList<Connection>()
        manager.addConnectionCallback { _ ->
            firstCallbackRunning.countDown()
            releaseFirstCallback.await(5, TimeUnit.SECONDS)
        }

        val installation = thread { manager.installConnection(connection) }
        assertTrue(firstCallbackRunning.await(5, TimeUnit.SECONDS))
        val addition = thread { manager.addConnectionCallback { added -> addedCallbackRuns += added } }
        addition.join(200)
        val runsWhileFirstCallbackRan = addedCallbackRuns.size
        releaseFirstCallback.countDown()
        installation.join(5_000)
        addition.join(5_000)

        assertEquals(0, runsWhileFirstCallbackRan)
        assertSame(connection, addedCallbackRuns.single())
    }

    // The supervisor decided to replace it, then jnats reconnected it.
    @Test
    fun `keeps a connection that reconnected before the forced reconnect`() = runBlocking {
        val unreachableNatsUrl = "nats://127.0.0.1:${findFreePort()}"
        val manager = manager(unreachableNatsUrl)
        val connection = StatusConnection(Connection.Status.CONNECTED)
        manager.installConnection(connection.proxy)

        // A replacement would retry connecting until the timeout.
        withTimeout(5.seconds) {
            manager.replaceUnlessReconnected(connection.proxy, "the connection stayed RECONNECTING for at least 30s")
        }

        manager.publish("subject", ByteArray(0))

        assertFalse(connection.closed.isCompleted)
        assertEquals(listOf("subject"), connection.publishedSubjects)
    }

    // A connection left open keeps jnats' own reconnect loop running next to the manager's.
    @Test
    fun `closes a still disconnected connection before connecting a new one`() = runBlocking {
        val unreachableNatsUrl = "nats://127.0.0.1:${findFreePort()}"
        val manager = manager(unreachableNatsUrl)
        val connection = StatusConnection(Connection.Status.RECONNECTING)
        manager.installConnection(connection.proxy)

        val replacement = launch(Dispatchers.IO) {
            manager.replaceUnlessReconnected(connection.proxy, "the connection stayed RECONNECTING for at least 30s")
        }
        try {
            withTimeout(5.seconds) { connection.closed.await() }
            assertTrue(replacement.isActive, "the replacement finished without a NATS server")
        } finally {
            replacement.cancelAndJoin()
            manager.shutdown()
        }
    }

    // As often as jnats' own reconnect, not with the growing delays of the first connect. Each failed attempt logs one
    // line, with its reason.
    @Test
    fun `a forced reconnect retries every 2 seconds, logging one line per attempt`() = runBlocking {
        val unreachableNatsUrl = "nats://127.0.0.1:${findFreePort()}"
        val manager = manager(unreachableNatsUrl)
        val connection = StatusConnection(Connection.Status.RECONNECTING)
        manager.installConnection(connection.proxy)
        val reason = "the connection stayed RECONNECTING for at least 30s"

        val retryMessages = startRecordingWarnings(NatsConnector::class.java).use { recorded ->
            val replacement = launch(Dispatchers.IO) {
                manager.replaceUnlessReconnected(connection.proxy, reason)
            }
            try {
                withTimeout(10.seconds) { awaitRetryMessages(recorded, count = 2) }
            } finally {
                replacement.cancelAndJoin()
                manager.shutdown()
            }
            recorded.messages.take(2)
        }

        val expectedMessage = Regex("""Failed to connect to NATS \(.+\); retrying in 2s""")
        assertTrue(retryMessages.all { message -> expectedMessage.matches(message) }, retryMessages.toString())
    }

    @Test
    fun `replaces a closed connection`() {
        val reason = findReplacementReason(Connection.Status.CLOSED, Duration.ZERO, 30.seconds)

        assertEquals("the connection is CLOSED", reason)
    }

    @Test
    fun `replaces a connection disconnected for the failover timeout`() {
        val reason = findReplacementReason(Connection.Status.RECONNECTING, 30.seconds, 30.seconds)

        assertEquals("the connection stayed RECONNECTING for at least 30s", reason)
    }

    @Test
    fun `keeps a connection disconnected for less than the failover timeout`() {
        val reason = findReplacementReason(Connection.Status.RECONNECTING, 29.seconds, 30.seconds)

        assertNull(reason)
    }

    @Test
    fun `keeps a disconnected connection when the failover timeout is zero`() {
        val reason = findReplacementReason(Connection.Status.DISCONNECTED, 10.minutes, Duration.ZERO)

        assertNull(reason)
    }

    private suspend fun awaitRetryMessages(recorded: RecordedLogMessages, count: Int) {
        while (recorded.messages.count(::isRetryMessage) < count) {
            delay(50.milliseconds)
        }
    }

    private fun isRetryMessage(message: String): Boolean = message.startsWith("Failed to connect to NATS")

    private fun findFreePort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    // A connection whose status stays [status]; it records what is published on it and completes [closed] on close.
    private class StatusConnection(status: Connection.Status) {
        val closed = CompletableDeferred<Unit>()
        val publishedSubjects = CopyOnWriteArrayList<String>()
        private val handler = InvocationHandler { _, method, arguments ->
            when (method.name) {
                "getStatus" -> status
                "publish" -> record(arguments[0] as String)
                "close" -> closed.complete(Unit)
                else -> null
            }
        }
        val proxy = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Connection::class.java),
            handler,
        ) as Connection

        private fun record(subject: String) {
            publishedSubjects.add(subject)
        }
    }

    private fun manager(natsUrl: String): NatsFailoverConnectionManager = NatsFailoverConnectionManager(
        natsUrl = natsUrl,
        networkId = "network",
        networkSecret = "secret",
        errorListener = NatsErrorListener(),
        failoverReconnectAfter = 30.seconds,
    )
}
