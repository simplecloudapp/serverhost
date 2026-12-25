package app.simplecloud.serverhost.runtime.update

import build.buf.gen.simplecloud.controller.v2.ServerhostKeepAliveResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

/**
 * Restarts the serverhost through the update command when the controller reports an update, or through the restart
 * command when it requests a restart; the command stops this process and starts a new one. One command at a time:
 * requests are ignored while a command is starting or has not ended (see [StartedRestartCommand.awaitEnd]), and within
 * the cooldown after the last start.
 *
 * @param currentVersion the version of this build; `null` when it is unknown, which turns updates off
 * @param dispatcher runs the starts of the commands and the polls of their sessions, which block a thread
 */
internal class ServerhostRestartCoordinator(
    private val currentVersion: String?,
    private val launcher: ServerhostRestartLauncher,
    private val clock: Clock,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val logger = LogManager.getLogger(ServerhostRestartCoordinator::class.java)
    private val commandFailureHandler = CoroutineExceptionHandler { _, error ->
        logger.error("Waiting for the end of the update or restart command failed", error)
    }
    private val scope = CoroutineScope(SupervisorJob() + dispatcher + commandFailureHandler)
    private val commandReserved = AtomicBoolean(false)
    private val nextCommandAllowedAtMillis = AtomicLong(0L)

    /**
     * Whether updates are handled at all; they are not when the running version is unknown. Restarts don't depend
     * on it.
     */
    val updatesEnabled = currentVersion != null

    /**
     * Updates the serverhost through the update command when [keepAliveResponse] reports a new version. The response is
     * ignored while an update or restart command runs or during the cooldown after the last start.
     */
    fun onKeepAliveResponse(keepAliveResponse: ServerhostKeepAliveResponse) {
        val runningVersion = currentVersion
        when {
            !keepAliveResponse.needsUpdate -> Unit
            runningVersion == null -> Unit
            else -> requestUpdate(keepAliveResponse.updateVersion.trim(), runningVersion.trim())
        }
    }

    // The keep-alive repeats the update while the command runs, so an ignored update is not logged.
    private fun requestUpdate(updateVersion: String, runningVersion: String) {
        val reserved = reserveCommand()
        if (reserved) {
            warnIfVersionSuspicious(updateVersion, runningVersion)
            logger.info("A new serverhost version is available: {}", updateVersion)
            scope.launch {
                runCommand("update") { launcher.startUpdateCommand(updateVersion) }
            }
        }
    }

    /**
     * Restarts the serverhost through the restart command, without updating it. The request is ignored while an
     * update or restart command runs or during the cooldown after the last start.
     */
    fun requestRestart() {
        val reserved = reserveCommand()
        when {
            reserved -> scope.launch { runCommand("restart", launcher::startRestartCommand) }

            else -> logger.info(
                "Ignoring the restart request; an update or restart command is running or was started recently",
            )
        }
    }

    /**
     * Reserves the start of an update or restart command, unless one runs or the cooldown after the last start has not
     * passed. It is reserved when the request arrives, so requests that arrive before the command is started are
     * turned away.
     */
    private fun reserveCommand(): Boolean {
        if (!commandReserved.compareAndSet(false, true)) return false

        // Checked while holding the reservation, so no other request can start a command in between.
        val now = clock.millis()
        if (now < nextCommandAllowedAtMillis.get()) {
            commandReserved.set(false)
            return false
        }
        nextCommandAllowedAtMillis.set(now + COMMAND_RETRY_COOLDOWN.inWholeMilliseconds)
        return true
    }

    // The reservation is held until the command has ended, or failed to start, so that only one command runs at a time.
    private suspend fun runCommand(commandName: String, start: () -> StartedRestartCommand) {
        try {
            val command = tryStartCommand(commandName, start)
            if (command != null) {
                awaitCommandEnd(commandName, command)
            }
        } finally {
            commandReserved.set(false)
        }
    }

    // Returns null when the command failed to start.
    @Suppress("TooGenericExceptionCaught") // whatever the start failed with, a later request tries again
    private fun tryStartCommand(commandName: String, start: () -> StartedRestartCommand): StartedRestartCommand? {
        logger.info("Starting the {} command", commandName)
        return try {
            start()
        } catch (e: Exception) {
            logger.error(
                "The {} command failed to start; a request at least {} after this one tries again",
                commandName,
                COMMAND_RETRY_COOLDOWN,
                e,
            )
            null
        }
    }

    private suspend fun awaitCommandEnd(commandName: String, command: StartedRestartCommand) {
        logger.info("The {} command started; waiting for it to stop and restart the serverhost", commandName)
        command.awaitEnd()
        logger.info("The {} command has ended", commandName)
    }

    fun stop() {
        scope.cancel(CancellationException("Serverhost restart coordinator stopped"))
    }

    private fun warnIfVersionSuspicious(updateVersion: String, runningVersion: String) {
        if (updateVersion.isBlank() || runningVersion.isBlank()) return

        val comparison = ParsedVersion.compare(updateVersion, runningVersion)
        when {
            comparison == null -> logger.warn(
                "Could not compare current version '{}' with update version '{}'; proceeding with update",
                runningVersion,
                updateVersion,
            )

            comparison <= 0 -> logger.warn(
                "Proceeding with non-newer update target '{}' while current version is '{}'",
                updateVersion,
                runningVersion,
            )
        }
    }

    private companion object {
        val COMMAND_RETRY_COOLDOWN = 30.seconds
    }
}
