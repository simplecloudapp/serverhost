package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.process.runAndReadOutput
import org.apache.logging.log4j.LogManager
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

class TmuxMultiplexer : TerminalMultiplexer {

    override val name: String = "tmux"

    override fun isAvailable(): Boolean {
        val version = readVersion()
        return when {
            version == null -> false

            supportsSessionEnvironment(version) -> true

            else -> {
                logger.warn("tmux 3.2 or newer is required; found '{}'", version)
                false
            }
        }
    }

    // `null` if tmux isn't installed or doesn't tell.
    private fun readVersion(): String? = try {
        val result = runAndReadOutput(listOf("tmux", "-V"), COMMAND_TIMEOUT)
        when (result.exitCode) {
            0 -> result.output.trim()
            else -> null
        }
    } catch (ignored: IOException) {
        null
    }

    internal fun supportsSessionEnvironment(version: String): Boolean {
        val match = Regex("""^tmux (\d+)\.(\d+)[a-z]?(?:[- ].*)?$""").matchEntire(version)
            ?: return false
        val major = match.groupValues[1].toIntOrNull() ?: return false
        val minor = match.groupValues[2].toIntOrNull() ?: return false
        return major > 3 || (major == 3 && minor >= 2)
    }

    private fun escapeArgument(argument: String): String {
        // tmux also parses argv: a trailing semicolon needs one extra backslash.
        return when {
            argument.endsWith(";") -> argument.dropLast(1) + "\\;"
            else -> argument
        }
    }

    internal fun buildDetachedCommand(
        sessionName: String,
        command: String,
        workingDir: File,
        environment: Map<String, String> = emptyMap(),
    ): ProcessBuilder {
        val sessionOptions = listOf("new-session", "-d", "-s", sessionName, "-c", workingDir.absolutePath)
        // The tmux daemon does not inherit the client's environment for each new session.
        val environmentOptions = environment.flatMap { (key, value) -> listOf("-e", "$key=$value") }
        val sessionCommand = listOf("sh", "-c", command)
        val arguments = sessionOptions + environmentOptions + sessionCommand
        val escapedArguments = arguments.map(::escapeArgument)
        val builder = ProcessBuilder(listOf("tmux") + escapedArguments)
        builder.directory(workingDir)
        builder.environment().putAll(environment)
        return builder
    }

    // When the last session ends, the tmux server exits. A new-session that reaches it in that moment fails with
    // "server exited unexpectedly" and creates nothing, so a failed attempt is retried and then starts a new server.
    override fun startDetached(
        sessionName: String,
        command: String,
        workingDir: File,
        environment: Map<String, String>,
    ) {
        val builder = buildDetachedCommand(sessionName, command, workingDir, environment)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        startDetached(builder, sessionName, attempt = 1)
    }

    private tailrec fun startDetached(builder: ProcessBuilder, sessionName: String, attempt: Int) {
        val client = builder.start()
        val exited = client.waitFor(COMMAND_TIMEOUT.inWholeSeconds, TimeUnit.SECONDS)
        when {
            !exited -> {
                client.destroyForcibly()
                throw IOException("tmux did not create the session $sessionName within $COMMAND_TIMEOUT")
            }

            client.exitValue() == 0 -> Unit

            attempt < SESSION_START_ATTEMPTS -> {
                logger.warn(
                    "tmux failed to create the session {}, retrying ({}/{})",
                    sessionName,
                    attempt,
                    SESSION_START_ATTEMPTS,
                )
                Thread.sleep(SESSION_START_RETRY_DELAY_MILLIS)
                startDetached(builder, sessionName, attempt + 1)
            }

            else -> throw IOException(
                "tmux failed to create the session $sessionName (exit code ${client.exitValue()})",
            )
        }
    }

    override fun buildAttachCommand(sessionName: String): String = "tmux attach -t $sessionName"

    // `=` makes tmux match the session name exactly instead of by prefix. has-session also fails when no tmux server
    // runs, which means there is no session either.
    override fun sessionExists(sessionName: String): Boolean {
        val process = ProcessBuilder("tmux", "has-session", "-t", "=$sessionName")
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        val exited = process.waitFor(COMMAND_TIMEOUT.inWholeSeconds, TimeUnit.SECONDS)
        if (!exited) {
            process.destroyForcibly()
            throw IOException("tmux did not tell whether the session $sessionName exists within $COMMAND_TIMEOUT")
        }
        val exitCode = process.exitValue()
        return exitCode == 0
    }

    // The session command starts with `exec`, so the pane's process is the program itself. `=` makes tmux match the
    // session name exactly instead of by prefix, so another session (Lobby-12 for Lobby-1) is never picked up.
    // list-panes takes a window target, so the trailing `:` is needed: without it tmux falls back to a prefix match.
    override fun findProcessPid(sessionName: String): Long? {
        val listPanesCommand = listOf("tmux", "list-panes", "-s", "-t", "=$sessionName:", "-F", "#{pane_pid}")
        return try {
            val result = runAndReadOutput(listPanesCommand, COMMAND_TIMEOUT)
            val firstLine = result.output.lines().first().trim()
            when (result.exitCode) {
                0 -> firstLine.toLongOrNull()
                else -> null
            }
        } catch (exception: IOException) {
            logger.debug("Failed to find PID for tmux session $sessionName", exception)
            null
        }
    }

    override fun killSession(sessionName: String): Boolean = try {
        val result = runAndReadOutput(listOf("tmux", "kill-session", "-t", "=$sessionName"), COMMAND_TIMEOUT)
        result.exitCode == 0
    } catch (exception: IOException) {
        logger.warn("Failed to kill tmux session $sessionName", exception)
        false
    }

    companion object {
        private val logger = LogManager.getLogger(TmuxMultiplexer::class.java)
        private val COMMAND_TIMEOUT = 5.seconds
        private const val SESSION_START_ATTEMPTS = 3
        private const val SESSION_START_RETRY_DELAY_MILLIS = 100L
    }
}
