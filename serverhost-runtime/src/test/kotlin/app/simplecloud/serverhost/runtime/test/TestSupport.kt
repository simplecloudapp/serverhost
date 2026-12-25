package app.simplecloud.serverhost.runtime.test

import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.NetworkCredentials
import io.nats.client.Connection
import io.nats.client.Message
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture

fun createNoopNatsConnection(): Connection {
    val handler = java.lang.reflect.InvocationHandler { _, method, _ ->
        when (method.name) {
            "getStatus" -> Connection.Status.CONNECTED
            "isClosed" -> false
            "toString" -> "NoopNatsConnection"
            else -> defaultValue(method.returnType)
        }
    }

    return Proxy.newProxyInstance(
        Connection::class.java.classLoader,
        arrayOf(Connection::class.java),
        handler,
    ) as Connection
}

/** A NATS sender that drops what is published and fails every request. */
class NoopNatsSender : NatsSender {
    override fun publish(subject: String, body: ByteArray) = Unit

    override fun request(subject: String, body: ByteArray): CompletableFuture<Message> =
        CompletableFuture.failedFuture(IllegalStateException("Unexpected request on '$subject'"))
}

/** The network credentials tests run with. */
val TEST_NETWORK_CREDENTIALS = NetworkCredentials("test-network", "test-secret")

private fun defaultValue(returnType: Class<*>): Any? {
    if (!returnType.isPrimitive) {
        return null
    }

    return when (returnType) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Double.TYPE -> 0.0
        java.lang.Float.TYPE -> 0f
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Character.TYPE -> '\u0000'
        java.lang.Void.TYPE -> null
        else -> null
    }
}
