package app.simplecloud.serverhost.runtime.nats

import io.nats.client.Connection
import io.nats.client.ErrorListener
import io.nats.client.Nats
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class NatsFailoverConnectionManagerIntegrationTest {

    // Run with NATS_TEST_URL pointing to an isolated broker without authentication.
    @Test
    fun `requests use network inboxes before and after a full reconnect`() = runBlocking {
        val natsUrl = System.getenv("NATS_TEST_URL")
        assumeTrue(!natsUrl.isNullOrBlank(), "set NATS_TEST_URL to run the NATS integration test")

        Nats.connect(natsUrl).use { legacyPeer ->
            val subject = "network1.test.${UUID.randomUUID()}"
            val replySubjects = LinkedBlockingQueue<String>()
            legacyPeer.createDispatcher { message ->
                replySubjects.add(message.replyTo)
                legacyPeer.publish(message.replyTo, message.data)
            }.subscribe(subject)
            legacyPeer.flush(java.time.Duration.ofSeconds(5))

            val manager = NatsFailoverConnectionManager(
                natsUrl = requireNotNull(natsUrl),
                networkId = "network1",
                networkSecret = "secret",
                errorListener = object : ErrorListener {},
                failoverReconnectAfter = 5.seconds,
            )
            val currentConnection = AtomicReference<Connection>()
            manager.addConnectionCallback { connection -> currentConnection.set(connection) }
            manager.start()
            try {
                assertRequestUsesNetworkInbox(manager, currentConnection, subject, replySubjects)

                currentConnection.get().close()
                assertRequestUsesNetworkInbox(manager, currentConnection, subject, replySubjects)
            } finally {
                manager.shutdown()
            }
        }
    }

    private suspend fun assertRequestUsesNetworkInbox(
        manager: NatsFailoverConnectionManager,
        currentConnection: AtomicReference<Connection>,
        subject: String,
        replySubjects: LinkedBlockingQueue<String>,
    ) {
        awaitConnected(currentConnection)
        val pendingResponse = manager.request(subject, "keepalive".toByteArray())
        val response = pendingResponse.get(5, TimeUnit.SECONDS)
        assertEquals("keepalive", response.data.toString(Charsets.UTF_8))

        val replySubject = assertNotNull(replySubjects.poll(5, TimeUnit.SECONDS))
        assertTrue(replySubject.startsWith("network1._INBOX."), "unscoped reply subject: $replySubject")
    }

    private suspend fun awaitConnected(currentConnection: AtomicReference<Connection>) {
        withTimeout(10_000) {
            while (currentConnection.get()?.status != Connection.Status.CONNECTED) {
                delay(50)
            }
        }
    }
}
