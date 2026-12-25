package app.simplecloud.serverhost.runtime.process

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class CommandResultTest {

    @Test
    fun `returns the exit code and the output with the error output`() {
        val result = runAndReadOutput(listOf("sh", "-c", "echo out; echo err >&2; exit 3"), 5.seconds)

        assertEquals(3, result.exitCode)
        assertEquals("out\nerr\n", result.output)
    }

    // Read before waiting, the output of a command that hangs would block until it exits.
    @Test
    fun `a command that hangs fails after the timeout`() {
        val start = TimeSource.Monotonic.markNow()
        val hangingCommand = listOf("sh", "-c", "echo started; sleep 30")

        assertFailsWith<IOException> { runAndReadOutput(hangingCommand, 300.milliseconds) }

        val elapsed = start.elapsedNow()
        assertTrue(elapsed < 10.seconds, "took $elapsed")
    }

    // Read after waiting, a command that fills the pipe would block until the timeout.
    @Test
    fun `a command with more output than a pipe holds finishes`() {
        val result = runAndReadOutput(listOf("sh", "-c", "head -c 1000000 /dev/zero"), 10.seconds)

        assertEquals(0, result.exitCode)
        assertEquals(1_000_000, result.output.length)
    }
}
