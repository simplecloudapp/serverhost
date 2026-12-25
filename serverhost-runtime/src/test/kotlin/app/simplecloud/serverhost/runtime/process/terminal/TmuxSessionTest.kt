package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.Program
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Runs against a real tmux (skipped where tmux 3.2+ is missing): the tracked PID is the program itself, recovery
 * accepts it, stop ends it, and a session whose name only starts with the same text is never picked up.
 */
class TmuxSessionTest {

    @TempDir
    lateinit var tempDir: Path

    private val tmux = TmuxMultiplexer()
    private val findJava = { _: String -> null }

    @Test
    fun `the pane process is the program and stop ends it`() {
        assumeTrue(tmux.isAvailable(), "tmux 3.2+ not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val host = TerminalHost(tmux, findJava)

        val running = host.start(
            LaunchSpec(name, Program(listOf("/bin/sleep", "60")), tempDirectory()),
        )
        try {
            val pid = running.ref.id.toLong()
            val command = ProcessHandle.of(pid).get().info().command().orElse("")
            assertTrue(command.endsWith("sleep"), command)
            assertFalse(host.recover(name, running.ref).exit.isDone)
            assertTrue(running.stop())
            running.exit.get(10, TimeUnit.SECONDS)
        } finally {
            tmux.killSession(name)
        }
    }

    @Test
    fun `a session is matched by its exact name`() {
        assumeTrue(tmux.isAvailable(), "tmux 3.2+ not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val longer = "${name}2"
        val directory = tempDirectory()
        tmux.startDetached(longer, "exec sleep 60", directory.toFile(), emptyMap())

        try {
            assertEquals(null, tmux.findProcessPid(name))
            assertFalse(tmux.killSession(name))
            assertTrue(tmux.findProcessPid(longer) != null)
        } finally {
            tmux.killSession(longer)
        }
    }

    @Test
    fun `a session started right after the last one ended is created`() {
        assumeTrue(tmux.isAvailable(), "tmux 3.2+ not installed")
        val host = TerminalHost(tmux, findJava)
        val directory = tempDirectory()

        // Ending the only session makes the tmux server exit; a start right after must not get lost in that moment.
        val stopped = (1..5).map { round ->
            val name = "simplecloud-test-${System.nanoTime()}-$round"
            val running = host.start(
                LaunchSpec(name, Program(listOf("/bin/sleep", "60")), directory),
            )
            assertTrue(tmux.killSession(name))
            running
        }
        stopped.forEach { it.exit.get(10, TimeUnit.SECONDS) }
    }

    private fun tempDirectory(): Path = Files.createTempDirectory(tempDir, "tmux-session")
}
