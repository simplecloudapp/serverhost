package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.RunningProcess
import org.apache.logging.log4j.LogManager
import java.util.concurrent.CompletableFuture

/**
 * A process in a screen/tmux session. [handle] is `null` when a recovered process no longer exists.
 */
internal class TerminalProcess(
    private val sessionName: String,
    private val handle: ProcessHandle?,
    override val ref: ProcessRef,
    private val multiplexer: TerminalMultiplexer?,
) : RunningProcess {

    // ProcessHandle doesn't report exit codes.
    override val exit: CompletableFuture<Int?> = when (handle) {
        null -> CompletableFuture.completedFuture(null)
        else -> handle.onExit().thenApply<Int?> { null }
    }

    override fun stop(): Boolean {
        val process = handle ?: return false
        if (!process.isAlive) return false

        logger.info("Stopping process ${process.pid()} of $sessionName")
        val signalSent = process.destroy()
        when {
            signalSent -> logger.info("Stop signal sent to process ${process.pid()} of $sessionName")

            else -> {
                logger.warn("Failed to send stop signal to process ${process.pid()} of $sessionName")
                killSession()
            }
        }
        return true
    }

    override fun remove() = Unit

    // Without a multiplexer (neither screen nor tmux is installed) there is no session to kill.
    private fun killSession() {
        val installedMultiplexer = multiplexer ?: return
        logger.info("Attempting to stop $sessionName via its ${installedMultiplexer.name} session")
        installedMultiplexer.killSession(sessionName)
    }

    private companion object {
        private val logger = LogManager.getLogger(TerminalProcess::class.java)
    }
}
