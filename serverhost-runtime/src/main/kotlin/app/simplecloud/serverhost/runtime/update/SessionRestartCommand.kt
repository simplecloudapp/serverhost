package app.simplecloud.serverhost.runtime.update

import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexer
import kotlinx.coroutines.delay
import org.apache.logging.log4j.LogManager
import java.time.Clock
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/**
 * An update or restart command that runs in the detached session [sessionName] of [multiplexer], which the serverhost
 * created for it alone at [startedAt]. Its process isn't a child of the serverhost, so the session is polled: it has
 * ended when [DetachedSessionPoll.isLost] says so.
 */
internal class SessionRestartCommand(
    private val multiplexer: TerminalMultiplexer,
    private val sessionName: String,
    startedAt: Instant,
    startupGracePeriod: Duration,
    private val maxDuration: Duration,
    private val clock: Clock,
) : StartedRestartCommand {

    private val startupDeadline = startedAt + startupGracePeriod.toJavaDuration()
    private val endDeadline = startedAt + maxDuration.toJavaDuration()

    override suspend fun awaitEnd() {
        val sessionLost = awaitSessionLoss(DetachedSessionPoll())
        when {
            sessionLost -> logger.warn("The session '{}' of the command is gone", sessionName)
            else -> killStuckSession()
        }
    }

    /**
     * Polls the session until it is lost (`true`) or the maximum duration has passed (`false`).
     */
    private tailrec suspend fun awaitSessionLoss(poll: DetachedSessionPoll): Boolean {
        val sessionFound = isSessionFound()
        val nextPoll = poll.next(sessionFound)
        val now = clock.instant()
        val sessionLost = nextPoll.isLost(pastStartupDeadline = now >= startupDeadline)
        val pastEndDeadline = now >= endDeadline
        if (sessionLost || pastEndDeadline) {
            return sessionLost
        }

        delay(POLL_INTERVAL_MILLIS)
        return awaitSessionLoss(nextPoll)
    }

    @Suppress("TooGenericExceptionCaught") // a failed query counts as a miss, whatever the cause
    private fun isSessionFound(): Boolean {
        return try {
            val pid = multiplexer.findProcessPid(sessionName)
            pid != null
        } catch (error: Exception) {
            logger.debug("Failed to query the session '{}'", sessionName, error)
            false
        }
    }

    // The serverhost created this session for the command alone, so killing it only ends what the command started.
    // The servers and the serverhost run in sessions of their own.
    private fun killStuckSession() {
        logger.error("The command did not end within {}; killing its session '{}'", maxDuration, sessionName)
        val killed = multiplexer.killSession(sessionName)
        if (!killed) {
            logger.error("Could not kill the session '{}'", sessionName)
        }
    }

    private companion object {
        private val logger = LogManager.getLogger(SessionRestartCommand::class.java)
        private const val POLL_INTERVAL_MILLIS = 2_000L
    }
}
