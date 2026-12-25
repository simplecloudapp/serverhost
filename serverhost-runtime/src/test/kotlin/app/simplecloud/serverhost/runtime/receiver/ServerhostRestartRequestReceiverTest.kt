package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.test.CapturingDispatcher
import app.simplecloud.serverhost.runtime.test.CapturingNatsSender
import io.nats.client.Message
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerhostRestartRequestReceiverTest {

    @Test
    fun `subscribes to exact restart subject`() {
        val dispatcher = CapturingDispatcher()
        val receiver = createReceiver(CapturingNatsSender()) {}

        receiver.subscribe(dispatcher.dispatcher)

        assertEquals(setOf("network-a.serverhost.host-a.restart"), dispatcher.subscriptions())
    }

    @Test
    fun `replies empty and requests a restart, ignoring the payload`() {
        val sender = CapturingNatsSender()
        val dispatcher = CapturingDispatcher()
        val restartRequests = AtomicInteger()
        val receiver = createReceiver(sender) { restartRequests.incrementAndGet() }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.restart",
            data = byteArrayOf(1, 2, 3),
            replyTo = "reply.restart",
        )

        val reply = sender.published().single()
        assertEquals("reply.restart", reply.subject)
        assertContentEquals(ByteArray(0), reply.data)
        assertEquals(1, restartRequests.get())
    }

    @Test
    fun `replies before the restart is requested`() {
        val sender = CapturingNatsSender()
        val dispatcher = CapturingDispatcher()
        val repliesAtRestartRequest = AtomicInteger(-1)
        val receiver = createReceiver(sender) { repliesAtRestartRequest.set(sender.published().size) }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.restart",
            data = ByteArray(0),
            replyTo = "reply.restart",
        )

        assertEquals(1, repliesAtRestartRequest.get())
    }

    @Test
    fun `requests a restart without a reply subject`() {
        val sender = CapturingNatsSender()
        val dispatcher = CapturingDispatcher()
        val restartRequests = AtomicInteger()
        val receiver = createReceiver(sender) { restartRequests.incrementAndGet() }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(subject = "network-a.serverhost.host-a.restart", data = ByteArray(0))

        assertTrue(sender.published().isEmpty())
        assertEquals(1, restartRequests.get())
    }

    @Test
    fun `requests a restart when the reply can't be published`() {
        val dispatcher = CapturingDispatcher()
        val restartRequests = AtomicInteger()
        val receiver = ServerhostRestartRequestReceiver(
            networkId = "network-a",
            serverHostId = "host-a",
            natsSender = createDisconnectedSender(),
            requestRestart = { restartRequests.incrementAndGet() },
        )
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.restart",
            data = ByteArray(0),
            replyTo = "reply.restart",
        )

        assertEquals(1, restartRequests.get())
    }

    private fun createReceiver(
        sender: CapturingNatsSender,
        requestRestart: () -> Unit,
    ): ServerhostRestartRequestReceiver {
        return ServerhostRestartRequestReceiver(
            networkId = "network-a",
            serverHostId = "host-a",
            natsSender = sender,
            requestRestart = requestRestart,
        )
    }

    // A sender that fails like NatsFailoverConnectionManager before its first connection.
    private fun createDisconnectedSender(): NatsSender = object : NatsSender {
        override fun publish(subject: String, body: ByteArray) = error("NATS connection is not established")

        override fun request(subject: String, body: ByteArray): CompletableFuture<Message> =
            error("NATS connection is not established")
    }
}
