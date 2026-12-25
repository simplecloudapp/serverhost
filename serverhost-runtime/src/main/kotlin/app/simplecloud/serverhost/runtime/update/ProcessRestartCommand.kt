package app.simplecloud.serverhost.runtime.update

import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.logging.log4j.LogManager
import java.util.concurrent.TimeUnit
import kotlin.time.Duration

/**
 * An update or restart command that runs as a child process of the serverhost, started without a terminal
 * multiplexer. It has ended when [process] has exited.
 */
internal class ProcessRestartCommand(
    private val process: Process,
    private val maxDuration: Duration,
) : StartedRestartCommand {

    override suspend fun awaitEnd() {
        val exitedProcess = withTimeoutOrNull(maxDuration) { process.onExit().await() }
        when (exitedProcess) {
            null -> terminateStuckCommand()
            else -> logExitCode(exitedProcess.exitValue())
        }
    }

    private fun logExitCode(exitCode: Int) {
        when {
            isSuccessfulExitCode(exitCode) -> logger.info("The command exited with code {}", exitCode)
            else -> logger.error("The command failed with exit code {}", exitCode)
        }
    }

    // The shell running the command doesn't end the CLI it started, so those processes are terminated too.
    @Suppress("TooGenericExceptionCaught") // a process that can't be terminated is only logged, whatever the cause
    private fun terminateStuckCommand() {
        logger.error("The command still runs after {}; terminating it and the processes it started", maxDuration)
        try {
            val descendants = process.descendants().toList()
            val processes = descendants + process.toHandle()
            processes.forEach(ProcessHandle::destroy)
            process.waitFor(TERMINATION_GRACE_SECONDS, TimeUnit.SECONDS)
            val survivors = processes.filter(ProcessHandle::isAlive)
            survivors.forEach(ProcessHandle::destroyForcibly)
        } catch (error: Exception) {
            logger.error("Failed to terminate the stuck command", error)
        }
    }

    companion object {
        private val logger = LogManager.getLogger(ProcessRestartCommand::class.java)
        private const val TERMINATION_GRACE_SECONDS = 5L

        // A shell reports a command that a signal ended as 128 + the signal's number: 129 is SIGHUP, 130 SIGINT and
        // 143 SIGTERM. They count as success, but that a restart ends the command this way is unverified: the CLI's
        // native runner, which runs a serverhost without screen or tmux, stops it by signalling only its process. The
        // shell gets these signals when one reaches the serverhost's whole process group, such as Ctrl+C in its
        // terminal, and then the serverhost stops too.
        private val SIGNAL_EXIT_CODES = setOf(129, 130, 143)

        /** Whether [exitCode] means that the command did its job; see [SIGNAL_EXIT_CODES]. */
        internal fun isSuccessfulExitCode(exitCode: Int): Boolean = exitCode == 0 || exitCode in SIGNAL_EXIT_CODES
    }
}
