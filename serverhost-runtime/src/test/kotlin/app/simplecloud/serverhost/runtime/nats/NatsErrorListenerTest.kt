package app.simplecloud.serverhost.runtime.nats

import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import java.net.SocketException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NatsErrorListenerTest {

    // The WebSocket connection to NATS is reset every few minutes, and jnats reconnects within a second.
    @Test
    fun `logs a connection reset as a warning without a stack trace`() {
        val listener = NatsErrorListener()
        val reset = SocketException("Connection reset")

        val warnings = startRecordingWarnings(NatsErrorListener::class.java)
        val errors = startRecordingErrors(NatsErrorListener::class.java)
        try {
            listener.exceptionOccurred(null, reset)
        } finally {
            warnings.close()
            errors.close()
        }

        assertEquals(1, warnings.messages.size)
        assertTrue(
            "java.net.SocketException: Connection reset" in warnings.messages.single(),
            warnings.messages.single(),
        )
        assertTrue(warnings.exceptions.isEmpty())
        assertTrue(errors.messages.isEmpty())
    }

    @Test
    fun `logs any other exception as an error with its stack trace`() {
        val listener = NatsErrorListener()
        val failure = IllegalStateException("unexpected")

        val errors = startRecordingErrors(NatsErrorListener::class.java)
        errors.use { listener.exceptionOccurred(null, failure) }

        assertEquals(listOf<Throwable>(failure), errors.exceptions)
    }
}
