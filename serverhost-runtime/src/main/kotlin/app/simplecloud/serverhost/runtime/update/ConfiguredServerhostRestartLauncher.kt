package app.simplecloud.serverhost.runtime.update

import app.simplecloud.serverhost.runtime.process.inheritedEnvironment
import app.simplecloud.serverhost.runtime.process.startWithInheritedOutput
import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexer
import org.apache.logging.log4j.LogManager
import java.io.File
import java.time.Clock
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Starts the configured update and restart commands: in a detached session of [multiplexer], or as a child process
 * when no multiplexer is installed. Only the default commands get arguments added: any default command, update or
 * restart and in either setting, gets the CLI context of this installation, and a default update command in the
 * update setting is also pinned to the update version. A restart is never pinned, as it keeps the installed version.
 *
 * @param environment the serverhost's environment, whose PATH the command's PATH extends and whose HOME holds the CLI
 * config
 */
internal class ConfiguredServerhostRestartLauncher(
    private val settings: ServerhostRestartSettings,
    private val multiplexer: TerminalMultiplexer?,
    private val clock: Clock,
    private val environment: Map<String, String> = inheritedEnvironment(),
) : ServerhostRestartLauncher {

    // The serverhost runs in the directory the CLI installed it to.
    private val installationDirectory = File(System.getProperty("user.dir", "."))

    override fun startUpdateCommand(updateVersion: String): StartedRestartCommand {
        val configuredCommand = settings.updateCommand.trim()
        val cliContext = findCliContextOfDefault(configuredCommand)
        val extraArguments = buildUpdateArguments(configuredCommand, updateVersion, cliContext)
        val sessionName = buildUpdateSessionName(updateVersion, clock.millis())
        return startCommand(configuredCommand, extraArguments, sessionName)
    }

    override fun startRestartCommand(): StartedRestartCommand {
        val configuredCommand = settings.restartCommand.trim()
        val cliContext = findCliContextOfDefault(configuredCommand)
        val extraArguments = contextArgumentsForDefault(configuredCommand, cliContext)
        val sessionName = buildRestartSessionName(clock.millis())
        return startCommand(configuredCommand, extraArguments, sessionName)
    }

    // Reads the CLI's config only for a default command, the only kind that gets the context.
    private fun findCliContextOfDefault(configuredCommand: String): String? = when (configuredCommand) {
        in DEFAULT_COMMANDS -> CliContexts.findContextOf(
            installationDirectory.toPath(),
            CliContexts.findCliHome(environment),
        )

        else -> null
    }

    /**
     * Starts [configuredCommand] followed by [extraArguments]: in a detached session named [sessionName] if there is a
     * multiplexer, otherwise as a child process, which fails the start if it fails within the startup grace period.
     */
    private fun startCommand(
        configuredCommand: String,
        extraArguments: List<String>,
        sessionName: String,
    ): StartedRestartCommand {
        check(configuredCommand.isNotEmpty()) { "The command is empty" }

        val pathVariable = "PATH" to pathWithCommonDirectories(environment)
        val resolvedCommand = RestartCommandResolver.resolveCommand(configuredCommand, environment + pathVariable)
        val commandParts = listOf(resolvedCommand) + extraArguments
        val commandLine = commandParts.joinToString(" ")
        return when {
            multiplexer == null -> startProcess(listOf("sh", "-c", commandLine), pathVariable)
            else -> startSession(multiplexer, sessionName, commandLine, pathVariable)
        }
    }

    private fun startProcess(command: List<String>, pathVariable: Pair<String, String>): StartedRestartCommand {
        logger.info("Starting the command without a terminal multiplexer: {}", command)
        val process = startWithInheritedOutput(command, installationDirectory, mapOf(pathVariable))
        waitUpToGracePeriodAndFailIfEndedUnsuccessfully(process, pathVariable.second)
        return ProcessRestartCommand(process, settings.maxDuration)
    }

    private fun waitUpToGracePeriodAndFailIfEndedUnsuccessfully(process: Process, path: String) {
        val gracePeriod = settings.startupGracePeriod
        val ended = process.waitFor(gracePeriod.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        when {
            ended -> checkExitCode(process.exitValue(), path)
            else -> logger.info("The command still runs after {}; treating it as started", gracePeriod)
        }
    }

    private fun checkExitCode(exitCode: Int, path: String) {
        check(ProcessRestartCommand.isSuccessfulExitCode(exitCode)) {
            "The command failed with exit code $exitCode (PATH='$path')"
        }
    }

    // The session name has the time in it, so a session of that name after a failed start was created by this start,
    // and killing it ends nothing else.
    @Suppress("TooGenericExceptionCaught") // whatever keeps the session from starting, it must not keep running
    private fun startSession(
        multiplexer: TerminalMultiplexer,
        sessionName: String,
        commandLine: String,
        pathVariable: Pair<String, String>,
    ): StartedRestartCommand {
        val attachCommand = multiplexer.buildAttachCommand(sessionName)
        logger.info(
            "Starting the command in {} session '{}' (attach with '{}'): {}",
            multiplexer.name,
            sessionName,
            attachCommand,
            commandLine,
        )
        try {
            multiplexer.startDetached(sessionName, commandLine, installationDirectory, mapOf(pathVariable))
        } catch (error: Exception) {
            multiplexer.killSession(sessionName)
            throw error
        }

        val startedAt = clock.instant()
        return SessionRestartCommand(
            multiplexer = multiplexer,
            sessionName = sessionName,
            startedAt = startedAt,
            startupGracePeriod = settings.startupGracePeriod,
            maxDuration = settings.maxDuration,
            clock = clock,
        )
    }

    companion object {
        private val logger = LogManager.getLogger(ConfiguredServerhostRestartLauncher::class.java)
        private val SAFE_VERSION_TOKEN = Regex("^[0-9A-Za-z._+-]+$")

        // tmux replaces `.` and `:` in a session name with `_`, so a name with them would never be found again.
        private val UNSAFE_SESSION_NAME_CHARACTERS = Regex("[^a-z0-9_-]")

        // The defaults, and the `sc` forms that were the defaults before and that properties files may still spell out.
        private val DEFAULT_UPDATE_COMMANDS = setOf(
            ServerhostRestartSettings.DEFAULT_UPDATE_COMMAND,
            "sc restart --update --no-stop-servers",
        )

        private val DEFAULT_RESTART_COMMANDS = setOf(
            ServerhostRestartSettings.DEFAULT_RESTART_COMMAND,
            "sc restart serverhost --no-update --no-stop-servers",
        )

        private val DEFAULT_COMMANDS = DEFAULT_UPDATE_COMMANDS + DEFAULT_RESTART_COMMANDS

        /**
         * The arguments added to the update command [configuredCommand]: `--set serverhost=<[updateVersion]>` for a
         * default update command, unless the version is blank or unsafe, followed by those of
         * [contextArgumentsForDefault].
         */
        internal fun buildUpdateArguments(
            configuredCommand: String,
            updateVersion: String,
            cliContext: String?,
        ): List<String> {
            val versionPinArguments = when (configuredCommand) {
                in DEFAULT_UPDATE_COMMANDS -> buildVersionPinArguments(updateVersion)
                else -> emptyList()
            }
            val contextArguments = contextArgumentsForDefault(configuredCommand, cliContext)
            return versionPinArguments + contextArguments
        }

        /**
         * The `--context` of this installation, [cliContext], for any default command [configuredCommand], update or
         * restart and in either setting, so the CLI restarts this serverhost even when another context is active; none
         * for any other. These are all the arguments a restart command gets.
         */
        internal fun contextArgumentsForDefault(configuredCommand: String, cliContext: String?): List<String> =
            when (configuredCommand) {
                in DEFAULT_COMMANDS -> CliContexts.buildContextArguments(cliContext)
                else -> emptyList()
            }

        private fun buildVersionPinArguments(updateVersion: String): List<String> = when {
            updateVersion.isBlank() -> {
                logger.warn("The controller sent no update version; updating without a version pin")
                emptyList()
            }

            !SAFE_VERSION_TOKEN.matches(updateVersion) -> {
                logger.warn(
                    "The update version '{}' contains unsafe characters; updating without a version pin",
                    updateVersion,
                )
                emptyList()
            }

            else -> listOf("--set", "serverhost=$updateVersion")
        }

        internal fun buildUpdateSessionName(updateVersion: String, nowMillis: Long): String {
            val lowerCaseVersion = updateVersion.lowercase(Locale.ENGLISH)
            val sanitizedVersion = lowerCaseVersion.replace(UNSAFE_SESSION_NAME_CHARACTERS, "-")
            val versionPart = sanitizedVersion.ifBlank { "unknown" }
            return "sc-updater-$versionPart-$nowMillis"
        }

        internal fun buildRestartSessionName(nowMillis: Long): String = "sc-restart-$nowMillis"
    }
}
