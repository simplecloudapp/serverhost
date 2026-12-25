package app.simplecloud.serverhost.runtime.update

import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class ProcessRestartCommandTest {

    @Test
    fun `a stuck command is terminated with the processes it started`() = runBlocking {
        // The shell stays in the foreground while its child sleeps, like `sh -c` while the restart command runs.
        val process = ProcessBuilder("sh", "-c", "sleep 60 & wait").start()
        val child = awaitFirstDescendant(process)
        val command = ProcessRestartCommand(process, maxDuration = 200.milliseconds)

        try {
            command.awaitEnd()
            child.onExit().get(5, TimeUnit.SECONDS)
        } finally {
            child.destroyForcibly()
            process.destroyForcibly()
        }

        assertFalse(process.isAlive, "the command is gone")
        assertFalse(child.isAlive, "the process it started is gone too")
    }

    @Test
    fun `a command that exits ends the wait`() = runBlocking {
        val process = ProcessBuilder("sh", "-c", "exit 3").start()
        val command = ProcessRestartCommand(process, maxDuration = 1.minutes)

        command.awaitEnd()

        assertFalse(process.isAlive)
    }

    @Test
    fun `exit code 0 and the codes of SIGHUP, SIGINT and SIGTERM count as success`() {
        val successfulCodes = listOf(0, 129, 130, 143)
        val failedCodes = listOf(1, 2, 127, 128, 137)

        assertTrue(successfulCodes.all(ProcessRestartCommand::isSuccessfulExitCode))
        assertTrue(failedCodes.none(ProcessRestartCommand::isSuccessfulExitCode))
    }

    private fun awaitFirstDescendant(process: Process): ProcessHandle {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            val child = process.descendants().findFirst()
            if (child.isPresent) return child.get()
            Thread.sleep(20)
        }
        error("the command started no process")
    }
}
