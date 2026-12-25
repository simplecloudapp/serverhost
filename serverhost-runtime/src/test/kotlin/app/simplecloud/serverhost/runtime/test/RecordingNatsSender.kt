package app.simplecloud.serverhost.runtime.test

import app.simplecloud.serverhost.runtime.nats.NatsSender
import io.nats.client.Message
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertTrue

/**
 * A NATS sender that records what is published and fails every request.
 */
class RecordingNatsSender : NatsSender {

    val published = CopyOnWriteArrayList<Pair<String, ByteArray>>()

    override fun publish(subject: String, body: ByteArray) {
        published += subject to body
    }

    override fun request(subject: String, body: ByteArray): CompletableFuture<Message> =
        CompletableFuture.failedFuture(IllegalStateException("Unexpected request on '$subject'"))

    fun topics(): List<String> = published.map { it.first }

    fun awaitTopic(topic: String) {
        val deadline = System.currentTimeMillis() + 5_000
        while (topic !in topics() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(topic in topics(), "expected $topic, got ${topics()}")
    }
}
