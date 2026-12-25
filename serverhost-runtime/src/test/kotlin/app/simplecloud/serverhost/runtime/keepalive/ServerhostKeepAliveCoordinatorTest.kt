package app.simplecloud.serverhost.runtime.keepalive

import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.NetworkCredentials
import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.process.java.JavaInstallationCache
import build.buf.gen.simplecloud.controller.v2.ServerhostKeepAliveResponse
import io.nats.client.Message
import io.nats.client.impl.NatsMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ServerhostKeepAliveCoordinatorTest {

    private val scheduler = TestCoroutineScheduler()
    private val handledResponses = CopyOnWriteArrayList<ServerhostKeepAliveResponse>()

    @Test
    fun `hands the controller's answer to the response handler`() {
        val sender = AnsweringNatsSender(firstReply = ::updateReply)

        sendKeepAlives(count = 1, sender, ::recordResponse)

        assertEquals(listOf(true), handledResponses.map { response -> response.needsUpdate })
    }

    @Test
    fun `keeps sending keep-alives after a request fails`() {
        val sender = AnsweringNatsSender(firstReply = { error("NATS connection is not established") })

        sendKeepAlives(count = 2, sender, ::recordResponse)

        assertEquals(2, sender.requests.get())
        assertEquals(listOf(true), handledResponses.map { response -> response.needsUpdate })
    }

    // jnats cancels a reply future when nobody answers the request or the connection closes.
    @Test
    fun `keeps sending keep-alives after the reply is cancelled`() {
        val sender = AnsweringNatsSender(firstReply = ::cancelledReply)

        sendKeepAlives(count = 2, sender, ::recordResponse)

        assertEquals(2, sender.requests.get())
        assertEquals(listOf(true), handledResponses.map { response -> response.needsUpdate })
    }

    @Test
    fun `keeps sending keep-alives after the response handler fails`() {
        val sender = AnsweringNatsSender(firstReply = ::updateReply)
        val handlerCalls = AtomicInteger()

        sendKeepAlives(count = 2, sender) { response -> failFirstThenRecord(handlerCalls, response) }

        assertEquals(2, sender.requests.get())
        assertEquals(listOf(true), handledResponses.map { response -> response.needsUpdate })
    }

    // Lets the coordinator send [count] keep-alives, one interval apart.
    private fun sendKeepAlives(count: Int, sender: NatsSender, onResponse: (ServerhostKeepAliveResponse) -> Unit) {
        val javaInstallations = JavaInstallationCache { emptyList() }
        val coordinator = ServerhostKeepAliveCoordinator(
            natsSender = sender,
            identity = ServerhostIdentity(NetworkCredentials("network", "secret"), "host"),
            startedAt = 0,
            javaInstallations = javaInstallations,
            onResponse = onResponse,
            dispatcher = StandardTestDispatcher(scheduler),
        )
        try {
            coordinator.start()
            scheduler.runCurrent()
            repeat(count - 1) {
                scheduler.advanceTimeBy(KEEP_ALIVE_INTERVAL)
                scheduler.runCurrent()
            }
        } finally {
            coordinator.stop()
        }
    }

    private fun recordResponse(response: ServerhostKeepAliveResponse) {
        handledResponses += response
    }

    private fun failFirstThenRecord(handlerCalls: AtomicInteger, response: ServerhostKeepAliveResponse) {
        val call = handlerCalls.incrementAndGet()
        check(call > 1) { "response handler failed" }
        recordResponse(response)
    }

    /** Answers the first request with [firstReply] and every later one with an update. */
    private class AnsweringNatsSender(
        private val firstReply: () -> CompletableFuture<Message>,
    ) : NatsSender {
        val requests = AtomicInteger()

        override fun publish(subject: String, body: ByteArray) = error("Unexpected publish on '$subject'")

        override fun request(subject: String, body: ByteArray): CompletableFuture<Message> {
            val request = requests.incrementAndGet()
            return when (request) {
                1 -> firstReply()
                else -> updateReply()
            }
        }
    }

    private companion object {
        val KEEP_ALIVE_INTERVAL = 10.seconds

        fun updateReply(): CompletableFuture<Message> {
            val response = ServerhostKeepAliveResponse.newBuilder()
                .setNeedsUpdate(true)
                .build()
            val reply = NatsMessage("reply", null, response.toByteArray())
            return CompletableFuture.completedFuture(reply)
        }

        fun cancelledReply(): CompletableFuture<Message> {
            val reply = CompletableFuture<Message>()
            reply.cancel(false)
            return reply
        }
    }
}
