package app.simplecloud.serverhost.runtime.nats

import io.nats.client.Message
import java.util.concurrent.CompletableFuture

/**
 * Publishes messages and sends requests on the serverhost's current NATS connection. The components that only send
 * hold this instead of a connection, so that they keep working after [NatsFailoverConnectionManager] replaced the
 * connection. Before the first connection, every call throws an [IllegalStateException].
 */
interface NatsSender {

    fun publish(subject: String, body: ByteArray)

    fun request(subject: String, body: ByteArray): CompletableFuture<Message>
}
