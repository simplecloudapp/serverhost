package app.simplecloud.serverhost.runtime.test

import app.simplecloud.serverhost.runtime.nats.NatsSender
import io.nats.client.*
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

data class PublishedNatsMessage(
    val subject: String,
    val data: ByteArray,
)

/**
 * A NATS sender that records what is published and requested. [answerRequest] returns the reply data of a request.
 */
class CapturingNatsSender(
    private val answerRequest: (subject: String, data: ByteArray) -> ByteArray = { subject, _ ->
        error("Unexpected request on '$subject'")
    },
) : NatsSender {
    private val publishedMessages = CopyOnWriteArrayList<PublishedNatsMessage>()
    private val requestMessages = CopyOnWriteArrayList<PublishedNatsMessage>()

    fun published(): List<PublishedNatsMessage> = publishedMessages.toList()

    fun requests(): List<PublishedNatsMessage> = requestMessages.toList()

    override fun publish(subject: String, body: ByteArray) {
        publishedMessages += PublishedNatsMessage(subject, body)
    }

    override fun request(subject: String, body: ByteArray): CompletableFuture<Message> {
        requestMessages += PublishedNatsMessage(subject, body)
        val reply = answerRequest(subject, body)
        return CompletableFuture.completedFuture(natsMessage(subject, reply, replyTo = null))
    }
}

class CapturingDispatcher {
    private val handlersBySubject = mutableMapOf<String, MessageHandler>()

    val dispatcher: Dispatcher = createDispatcher()

    fun subscriptions(): Set<String> = handlersBySubject.keys

    fun dispatch(
        subject: String,
        data: ByteArray,
        replyTo: String? = null,
    ) {
        val handler = handlersBySubject[subject]
            ?: error("No handler registered for subject '$subject'")
        handler.onMessage(natsMessage(subject, data, replyTo))
    }

    private fun createDispatcher(): Dispatcher {
        val proxySubscription = Proxy.newProxyInstance(
            Subscription::class.java.classLoader,
            arrayOf(Subscription::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "toString" -> "CapturingSubscription"
                else -> defaultValue(method.returnType)
            }
        } as Subscription

        val handler = java.lang.reflect.InvocationHandler { _, method, args ->
            when (method.name) {
                "subscribe" -> {
                    when {
                        args != null && args.size == 2 && args[0] is String && args[1] is MessageHandler -> {
                            handlersBySubject[args[0] as String] = args[1] as MessageHandler
                        }

                        args != null && args.size == 3 && args[0] is String && args[2] is MessageHandler -> {
                            handlersBySubject[args[0] as String] = args[2] as MessageHandler
                        }
                    }
                    proxySubscription
                }

                "toString" -> "CapturingDispatcher"

                else -> defaultValue(method.returnType)
            }
        }

        return Proxy.newProxyInstance(
            Dispatcher::class.java.classLoader,
            arrayOf(Dispatcher::class.java),
            handler,
        ) as Dispatcher
    }
}

private fun natsMessage(subject: String, data: ByteArray, replyTo: String?): Message {
    val handler = java.lang.reflect.InvocationHandler { _, method, _ ->
        when (method.name) {
            "getSubject" -> subject
            "getData" -> data
            "getReplyTo" -> replyTo
            "toString" -> "CapturingMessage(subject=$subject, replyTo=$replyTo)"
            else -> defaultValue(method.returnType)
        }
    }

    return Proxy.newProxyInstance(
        Message::class.java.classLoader,
        arrayOf(Message::class.java),
        handler,
    ) as Message
}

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
