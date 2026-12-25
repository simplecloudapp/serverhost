package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalMultiplexerFactoryTest {

    @Test
    fun `an unknown multiplexer name falls back to the first available one with a warning`() {
        val warnings = startRecordingWarnings(TerminalMultiplexerFactory::class.java).use { recorded ->
            TerminalMultiplexerFactory.getByNameOrDefault("unknown")
            recorded.messages.toList()
        }

        val expectedWarning = "The requested multiplexer 'unknown' is not available; using the first available one"
        assertEquals(listOf(expectedWarning), warnings)
    }
}
