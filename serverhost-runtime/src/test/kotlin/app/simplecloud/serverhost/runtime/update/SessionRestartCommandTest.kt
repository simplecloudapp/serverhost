package app.simplecloud.serverhost.runtime.update

import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexer
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SessionRestartCommandTest {

    @Test
    fun `without a startup grace period a session that never appears is lost after three misses`() = runTest {
        val multiplexer = ScriptedMultiplexer(foundPolls = 0)

        awaitEnd(multiplexer, startupGracePeriod = Duration.ZERO, maxDuration = 1.hours)

        assertEquals(3, multiplexer.polls.get())
    }

    @Test
    fun `misses before the startup deadline count, so a session that never appears is lost right after it`() = runTest {
        val multiplexer = ScriptedMultiplexer(foundPolls = 0)

        awaitEnd(multiplexer, startupGracePeriod = 10.seconds, maxDuration = 1.hours)

        // Polls every 2 s: at 0, 2, 4, 6 and 8 s before the deadline, and at 10 s, when the six misses make it lost.
        assertEquals(6, multiplexer.polls.get())
        assertEquals(10.seconds.inWholeMilliseconds, testScheduler.currentTime)
        assertEquals(emptyList(), multiplexer.killedSessions)
    }

    @Test
    fun `a running session is lost after three misses in a row`() = runTest {
        val multiplexer = ScriptedMultiplexer(foundPolls = 2)

        awaitEnd(multiplexer, startupGracePeriod = 1.hours, maxDuration = 1.hours)

        assertEquals(5, multiplexer.polls.get())
        assertEquals(emptyList(), multiplexer.killedSessions)
    }

    // The serverhost is still running, so the command ended without restarting it, or the session was lost.
    @Test
    fun `a lost session is logged as a warning`() = runTest {
        val multiplexer = ScriptedMultiplexer(foundPolls = 2)

        val warnings = startRecordingWarnings(SessionRestartCommand::class.java).use { recorded ->
            awaitEnd(multiplexer, startupGracePeriod = 1.hours, maxDuration = 1.hours)
            recorded.messages.toList()
        }

        assertEquals(listOf("The session '$SESSION_NAME' of the command is gone"), warnings)
    }

    @Test
    fun `a session that never appears within the grace period is polled until the maximum duration and killed`() =
        runTest {
            val multiplexer = ScriptedMultiplexer(foundPolls = 0)

            awaitEnd(multiplexer, startupGracePeriod = 1.hours, maxDuration = 1.minutes)

            assertEquals(1.minutes.inWholeMilliseconds, testScheduler.currentTime)
            assertEquals(listOf(SESSION_NAME), multiplexer.killedSessions)
        }

    @Test
    fun `a session still running after the maximum duration is killed`() = runTest {
        val multiplexer = ScriptedMultiplexer(foundPolls = Int.MAX_VALUE)

        val errors = startRecordingErrors(SessionRestartCommand::class.java).use { recorded ->
            awaitEnd(multiplexer, startupGracePeriod = Duration.ZERO, maxDuration = 1.minutes)
            recorded.messages.toList()
        }

        assertEquals(1.minutes.inWholeMilliseconds, testScheduler.currentTime)
        assertEquals(listOf(SESSION_NAME), multiplexer.killedSessions)
        assertEquals(listOf("The command did not end within 1m; killing its session '$SESSION_NAME'"), errors)
    }

    private suspend fun TestScope.awaitEnd(
        multiplexer: TerminalMultiplexer,
        startupGracePeriod: Duration,
        maxDuration: Duration,
    ) {
        val clock = SchedulerClock(testScheduler)
        val command = SessionRestartCommand(
            multiplexer = multiplexer,
            sessionName = SESSION_NAME,
            startedAt = clock.instant(),
            startupGracePeriod = startupGracePeriod,
            maxDuration = maxDuration,
            clock = clock,
        )
        command.awaitEnd()
    }

    /** The virtual time of [scheduler], so the session's deadlines move with the coroutines' delays. */
    private class SchedulerClock(private val scheduler: TestCoroutineScheduler) : Clock() {

        override fun instant(): Instant = Instant.ofEpochMilli(scheduler.currentTime)

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }

    /**
     * Finds the session in the first [foundPolls] polls and never after.
     */
    private class ScriptedMultiplexer(private val foundPolls: Int) : TerminalMultiplexer {

        val polls = AtomicInteger()
        val killedSessions = CopyOnWriteArrayList<String>()

        override val name = "scripted"

        override fun isAvailable() = true

        override fun startDetached(
            sessionName: String,
            command: String,
            workingDir: File,
            environment: Map<String, String>,
        ) = Unit

        override fun buildAttachCommand(sessionName: String): String = error("not used")

        override fun sessionExists(sessionName: String): Boolean = error("not used")

        override fun findProcessPid(sessionName: String): Long? = when {
            polls.incrementAndGet() <= foundPolls -> 42L
            else -> null
        }

        override fun killSession(sessionName: String): Boolean = killedSessions.add(sessionName)
    }

    private companion object {
        const val SESSION_NAME = "sc-updater-test"
    }
}
