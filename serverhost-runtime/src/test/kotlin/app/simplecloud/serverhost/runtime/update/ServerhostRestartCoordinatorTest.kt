package app.simplecloud.serverhost.runtime.update

import build.buf.gen.simplecloud.controller.v2.ServerhostKeepAliveResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class ServerhostRestartCoordinatorTest {

    private val updateAvailable = ServerhostKeepAliveResponse.newBuilder()
        .setNeedsUpdate(true)
        .setUpdateVersion("1.1.0")
        .build()

    @Test
    fun `a restart request after the cooldown while the restart command starts does not start a second command`() {
        val dispatcher = QueuedDispatcher()
        val clock = MovableClock()
        val releaseRestartStart = CountDownLatch(1)
        val launcher = FailingLauncher(releaseRestartStart)
        val coordinator = createCoordinator(dispatcher, launcher, clock = clock)

        try {
            coordinator.requestRestart()
            val firstRestart = thread { dispatcher.runQueued() }
            assertTrue(launcher.restartStartBegan.await(5, TimeUnit.SECONDS))

            clock.advance(PAST_COOLDOWN)
            coordinator.requestRestart()
            releaseRestartStart.countDown()
            firstRestart.join()
            dispatcher.runQueued()
        } finally {
            releaseRestartStart.countDown()
            coordinator.stop()
        }

        assertEquals(1, launcher.restartStarts.get())
    }

    @Test
    fun `a restart request after the cooldown starts the restart command again once the last start failed`() {
        val dispatcher = QueuedDispatcher()
        val clock = MovableClock()
        val launcher = FailingLauncher()
        val coordinator = createCoordinator(dispatcher, launcher, clock = clock)

        try {
            coordinator.requestRestart()
            dispatcher.runQueued()
            clock.advance(PAST_COOLDOWN)
            coordinator.requestRestart()
            dispatcher.runQueued()
        } finally {
            coordinator.stop()
        }

        assertEquals(2, launcher.restartStarts.get())
    }

    @Test
    fun `a restart request within the cooldown after a failed start does not start a second command`() {
        val dispatcher = QueuedDispatcher()
        val launcher = FailingLauncher()
        val coordinator = createCoordinator(dispatcher, launcher)

        try {
            coordinator.requestRestart()
            dispatcher.runQueued()
            coordinator.requestRestart()
            dispatcher.runQueued()
        } finally {
            coordinator.stop()
        }

        assertEquals(1, launcher.restartStarts.get())
    }

    @Test
    fun `a restart request right after an update started does not start the restart command`() {
        val dispatcher = QueuedDispatcher()
        val launcher = FailingLauncher()
        val coordinator = createCoordinator(dispatcher, launcher)

        try {
            coordinator.onKeepAliveResponse(updateAvailable)
            coordinator.requestRestart()
            dispatcher.runQueued()
        } finally {
            coordinator.stop()
        }

        assertEquals(1, launcher.updateStarts.get())
        assertEquals(0, launcher.restartStarts.get())
    }

    @Test
    fun `a restart request starts the restart command when the version is unknown`() {
        val dispatcher = QueuedDispatcher()
        val launcher = FailingLauncher()
        val coordinator = createCoordinator(dispatcher, launcher, currentVersion = null)

        try {
            coordinator.requestRestart()
            dispatcher.runQueued()
        } finally {
            coordinator.stop()
        }

        assertEquals(1, launcher.restartStarts.get())
    }

    @Test
    fun `a started command holds the reservation until it ends, also past the cooldown`() {
        val dispatcher = QueuedDispatcher()
        val clock = MovableClock()
        val launcher = RunningLauncher()
        val coordinator = createCoordinator(dispatcher, launcher, clock = clock)

        try {
            coordinator.requestRestart()
            dispatcher.runQueued()
            clock.advance(PAST_COOLDOWN)
            coordinator.requestRestart()
            coordinator.onKeepAliveResponse(updateAvailable)
            dispatcher.runQueued()
            val startsWhileRunning = launcher.starts.get()

            launcher.endCommand()
            dispatcher.runQueued()
            clock.advance(PAST_COOLDOWN)
            coordinator.requestRestart()
            dispatcher.runQueued()

            assertEquals(1, startsWhileRunning)
            assertEquals(2, launcher.starts.get())
        } finally {
            coordinator.stop()
        }
    }

    @Test
    fun `a keep-alive response without an update starts no command`() {
        val dispatcher = QueuedDispatcher()
        val launcher = FailingLauncher()
        val coordinator = createCoordinator(dispatcher, launcher)
        val noUpdate = ServerhostKeepAliveResponse.newBuilder()
            .setNeedsUpdate(false)
            .setUpdateVersion("1.1.0")
            .build()

        try {
            coordinator.onKeepAliveResponse(noUpdate)
            dispatcher.runQueued()
        } finally {
            coordinator.stop()
        }

        assertEquals(0, launcher.updateStarts.get())
    }

    @Test
    fun `an update is not started when the running version is unknown`() {
        val dispatcher = QueuedDispatcher()
        val launcher = FailingLauncher()
        val coordinator = createCoordinator(dispatcher, launcher, currentVersion = null)

        try {
            coordinator.onKeepAliveResponse(updateAvailable)
            dispatcher.runQueued()
        } finally {
            coordinator.stop()
        }

        assertEquals(0, launcher.updateStarts.get())
    }

    private fun createCoordinator(
        dispatcher: CoroutineDispatcher,
        launcher: ServerhostRestartLauncher,
        currentVersion: String? = "1.0.0",
        clock: Clock = Clock.systemUTC(),
    ): ServerhostRestartCoordinator {
        return ServerhostRestartCoordinator(
            currentVersion = currentVersion,
            launcher = launcher,
            dispatcher = dispatcher,
            clock = clock,
        )
    }

    /**
     * A clock that only moves when [advance] is called.
     */
    private class MovableClock : Clock() {
        private val millis = AtomicLong(0L)

        fun advance(duration: Duration) {
            millis.addAndGet(duration.inWholeMilliseconds)
        }

        override fun millis(): Long = millis.get()

        override fun instant(): Instant = Instant.ofEpochMilli(millis.get())

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this
    }

    /**
     * Counts the starts and fails each of them. A restart start waits for [releaseRestartStart] first.
     */
    private class FailingLauncher(
        private val releaseRestartStart: CountDownLatch = CountDownLatch(0),
    ) : ServerhostRestartLauncher {
        val updateStarts = AtomicInteger()
        val restartStarts = AtomicInteger()
        val restartStartBegan = CountDownLatch(1)

        override fun startUpdateCommand(updateVersion: String): StartedRestartCommand {
            updateStarts.incrementAndGet()
            throw IllegalStateException("update command failed")
        }

        override fun startRestartCommand(): StartedRestartCommand {
            restartStarts.incrementAndGet()
            restartStartBegan.countDown()
            releaseRestartStart.await()
            throw IllegalStateException("restart command failed")
        }
    }

    /**
     * Starts commands that run until [endCommand] is called, and counts the starts of both kinds.
     */
    private class RunningLauncher : ServerhostRestartLauncher {
        val starts = AtomicInteger()
        private val commandEnd = CompletableDeferred<Unit>()
        private val command = object : StartedRestartCommand {
            override suspend fun awaitEnd() = commandEnd.await()
        }

        fun endCommand() {
            commandEnd.complete(Unit)
        }

        override fun startUpdateCommand(updateVersion: String): StartedRestartCommand {
            starts.incrementAndGet()
            return command
        }

        override fun startRestartCommand(): StartedRestartCommand {
            starts.incrementAndGet()
            return command
        }
    }

    /**
     * Runs coroutines only when [runQueued] is called, on the calling thread.
     */
    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queued = ConcurrentLinkedQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queued.add(block)
        }

        fun runQueued() {
            while (true) {
                val block = queued.poll() ?: return
                block.run()
            }
        }
    }

    private companion object {
        // Just past the coordinator's 30 s cooldown.
        val PAST_COOLDOWN = 31.seconds
    }
}
