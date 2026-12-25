package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.Program
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Runs against a real screen (skipped where screen is missing): the tracked PID is the program in the session's
 * window, not the SCREEN process, recovery accepts it, and a stop reaches the program as SIGTERM. A record of the
 * SCREEN process, as earlier serverhosts wrote it, is recovered with the program.
 */
class ScreenSessionTest {

    private val screen = ScreenMultiplexer()
    private val findJava = { _: String -> null }

    @TempDir
    lateinit var directory: Path

    @Test
    fun `the window process is the program and stop ends it`() {
        assumeTrue(screen.isAvailable(), "screen not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val host = TerminalHost(screen, findJava)

        val running = host.start(LaunchSpec(name, Program(listOf("/bin/sleep", "60")), directory))
        try {
            val pid = running.ref.id.toLong()
            val command = ProcessHandle.of(pid).get().info().command().orElse("")
            assertTrue(command.endsWith("sleep"), command)
            assertFalse(host.recover(name, running.ref).exit.isDone)
            assertTrue(running.stop())
            running.exit.get(10, TimeUnit.SECONDS)
        } finally {
            screen.killSession(name)
        }
    }

    // The start wrapper stops its server gracefully only on SIGTERM; SCREEN would hang up the window instead.
    @Test
    fun `a stop reaches the program as SIGTERM`() {
        assumeTrue(screen.isAvailable(), "screen not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val host = TerminalHost(screen, findJava)

        val running = host.start(LaunchSpec(name, recordSignalProgram(), directory))
        try {
            awaitSignalTraps()
            running.stop()
            running.exit.get(10, TimeUnit.SECONDS)

            assertEquals("TERM", directory.resolve(SIGNAL_FILE).readText().trim())
        } finally {
            screen.killSession(name)
        }
    }

    @Test
    fun `a recorded SCREEN process is recovered as its program`() {
        assumeTrue(screen.isAvailable(), "screen not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val host = TerminalHost(screen, findJava)
        val running = host.start(LaunchSpec(name, recordSignalProgram(), directory))
        try {
            awaitSignalTraps()
            val program = ProcessHandle.of(running.ref.id.toLong()).get()
            val screenProcess = findScreenAncestor(program)
            val screenStartedAt = screenProcess.info().startInstant().get().toEpochMilli()
            val recordedRef = ProcessRef(screenProcess.pid().toString(), screenStartedAt)

            val recovered = host.recover(name, recordedRef)
            assertTrue(recovered.stop())
            recovered.exit.get(10, TimeUnit.SECONDS)

            assertEquals("TERM", directory.resolve(SIGNAL_FILE).readText().trim())
        } finally {
            screen.killSession(name)
        }
    }

    // Writes the first signal it gets, TERM or HUP, into SIGNAL_FILE and exits.
    private fun recordSignalProgram(): Program {
        val script = """
            trap 'echo TERM > $SIGNAL_FILE; exit 0' TERM
            trap 'echo HUP > $SIGNAL_FILE; exit 0' HUP
            touch $READY_FILE
            while true; do sleep 0.1; done
        """.trimIndent()
        return Program(listOf("/bin/sh", "-c", script))
    }

    private fun awaitSignalTraps() {
        val ready = directory.resolve(READY_FILE)
        val deadline = System.currentTimeMillis() + 5_000
        while (!Files.exists(ready) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertTrue(Files.exists(ready), "the program did not set up its signal traps")
    }

    private fun findScreenAncestor(process: ProcessHandle): ProcessHandle {
        val parent = process.parent().get()
        val command = parent.info().command().orElse("")
        return when {
            File(command).name.startsWith("screen", ignoreCase = true) -> parent
            else -> findScreenAncestor(parent)
        }
    }

    private companion object {
        const val SIGNAL_FILE = "signal.txt"
        const val READY_FILE = "ready.txt"
    }
}
