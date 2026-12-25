package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.process.runAndReadOutput
import org.apache.logging.log4j.LogManager
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/**
 * Runs sessions in GNU screen. `screen -ls` names each session's SCREEN process, which only manages the session; the
 * program runs in the session's window, a child of that process (see [findWindowProgram]).
 */
class ScreenMultiplexer : TerminalMultiplexer {

    override val name: String = "screen"

    override fun isAvailable(): Boolean = try {
        val result = runAndReadOutput(listOf("which", "screen"), COMMAND_TIMEOUT)
        result.exitCode == 0
    } catch (ignored: IOException) {
        false
    }

    internal fun buildDetachedCommand(
        sessionName: String,
        command: String,
        workingDir: File,
        environment: Map<String, String> = emptyMap(),
    ): ProcessBuilder {
        val builder = ProcessBuilder("screen", "-dmS", sessionName, "sh", "-c", command)
        builder.directory(workingDir)
        builder.environment().putAll(environment)
        return builder
    }

    // `screen -dmS` exits once the session runs, so its exit code tells whether the session was created.
    override fun startDetached(
        sessionName: String,
        command: String,
        workingDir: File,
        environment: Map<String, String>,
    ) {
        val client = buildDetachedCommand(sessionName, command, workingDir, environment)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start()
        val exited = client.waitFor(COMMAND_TIMEOUT.inWholeSeconds, TimeUnit.SECONDS)
        when {
            !exited -> {
                client.destroyForcibly()
                throw IOException("screen did not create the session $sessionName within $COMMAND_TIMEOUT")
            }

            client.exitValue() != 0 -> throw IOException(
                "screen failed to create the session $sessionName (exit code ${client.exitValue()})",
            )
        }
    }

    override fun buildAttachCommand(sessionName: String): String = "screen -r $sessionName"

    // `screen -ls` lists every session by its exact name.
    override fun sessionExists(sessionName: String): Boolean {
        val sessions = listSessions()
        val screenPid = extractSessionPidFromScreenList(sessions, sessionName)
        return screenPid != null
    }

    override fun findProcessPid(sessionName: String): Long? {
        val screenPid = findScreenPid(sessionName)
        val screen = when (screenPid) {
            null -> null
            else -> ProcessHandle.of(screenPid).orElse(null)
        }
        val program = when (screen) {
            null -> null
            else -> findWindowProgram(screen)
        }
        return program?.pid()
    }

    // `-S <pid>.<name>` names exactly one session; a bare name would also match `Lobby-12` for `Lobby-1`.
    override fun killSession(sessionName: String): Boolean {
        val screenPid = findListedScreenPid(sessionName) ?: return false
        val quitCommand = listOf("screen", "-X", "-S", "$screenPid.$sessionName", "quit")
        return try {
            val result = runAndReadOutput(quitCommand, COMMAND_TIMEOUT)
            result.exitCode == 0
        } catch (exception: IOException) {
            logger.warn("Failed to kill screen session $sessionName", exception)
            false
        }
    }

    // The SCREEN process of the session, found by its command line when `screen -ls` doesn't list it.
    private fun findScreenPid(sessionName: String): Long? {
        val listedPid = findListedScreenPid(sessionName)
        return when (listedPid) {
            null -> findScreenPidWithPgrep(sessionName)
            else -> listedPid
        }
    }

    private fun findListedScreenPid(sessionName: String): Long? = try {
        val sessions = listSessions()
        extractSessionPidFromScreenList(sessions, sessionName)
    } catch (exception: IOException) {
        logger.debug("Failed to list the screen sessions while looking for {}", sessionName, exception)
        null
    }

    private fun findScreenPidWithPgrep(sessionName: String): Long? = try {
        val pattern = buildPgrepPattern(sessionName)
        val result = runAndReadOutput(listOf("pgrep", "-f", pattern), COMMAND_TIMEOUT)
        extractPidFromPgrepOutput(result.output)
    } catch (exception: IOException) {
        logger.debug("Failed to find the screen session {} with pgrep", sessionName, exception)
        null
    }

    // `screen -ls` exits with 1 whether or not there are sessions, so only its output tells.
    private fun listSessions(): String {
        val result = runAndReadOutput(listOf("screen", "-ls"), COMMAND_TIMEOUT)
        return result.output
    }

    companion object {
        private val logger = LogManager.getLogger(ScreenMultiplexer::class.java)
        private val COMMAND_TIMEOUT = 5.seconds
        private val EXTENDED_REGEX_SPECIAL = Regex("""[.\[\]()*+?{}|^$\\]""")

        // macOS's screen starts every window through `login`, which then starts the program.
        private const val LOGIN = "login"
        private const val SCREEN_EXECUTABLE = "screen"

        /**
         * The program running in the window of the SCREEN process [screen], or `null` while the window is still
         * starting it. The program has to be tracked and signalled, not SCREEN: SCREEN answers a SIGTERM by hanging up
         * the window, and the start wrapper skips its graceful stop on a hang-up.
         *
         * SCREEN's child is the window; on macOS that child runs `login` as root, whose executable this process can't
         * read, and login's child runs the program. So a child that runs login, or whose executable can't be read, is
         * passed for its own child. A child that still runs its parent's executable has been forked but hasn't started
         * its own yet.
         */
        internal fun findWindowProgram(screen: ProcessHandle): ProcessHandle? {
            val child = screen.children().findFirst().orElse(null)
            return when (child) {
                null -> null
                else -> findProgramFromChild(screen, child)
            }
        }

        /**
         * The program of [process] if it is a SCREEN process, otherwise [process] itself. Serverhosts before this one
         * recorded the SCREEN process of a screen session, so their records are recovered with the program instead;
         * a SCREEN process without a program is kept.
         */
        internal fun findProgramIfScreen(process: ProcessHandle): ProcessHandle {
            val command = process.info().command().orElse("")
            // Some distributions install the executable as `screen-<version>`, with `screen` linking to it.
            val isScreen = File(command).name.startsWith(SCREEN_EXECUTABLE, ignoreCase = true)
            val program = when {
                isScreen -> findWindowProgram(process)
                else -> null
            }
            return program ?: process
        }

        internal fun extractSessionPidFromScreenList(output: String, sessionName: String): Long? {
            val escapedSessionName = Regex.escape(sessionName)
            val sessionPattern = Regex("""^\s*(\d+)\.$escapedSessionName\s+\(.*\)\s*$""")
            val lines = output.lines()
            val sessionLine = lines.firstNotNullOfOrNull { line -> sessionPattern.matchEntire(line) }
            return when (sessionLine) {
                null -> null
                else -> sessionLine.groupValues[1].toLongOrNull()
            }
        }

        // The session always runs `sh -c`, so the trailing ` sh -c ` keeps `Lobby-1` from matching `Lobby-12`.
        internal fun buildPgrepPattern(sessionName: String): String =
            "SCREEN -dmS ${sessionName.replace(EXTENDED_REGEX_SPECIAL, "\\\\$0")} sh -c "

        internal fun extractPidFromPgrepOutput(output: String): Long? {
            val lines = output.lines().map(String::trim)
            val firstPid = lines.firstOrNull(String::isNotBlank)
            return firstPid?.toLongOrNull()
        }

        private fun findProgramFromChild(parent: ProcessHandle, child: ProcessHandle): ProcessHandle? {
            val parentCommand = parent.info().command().orElse(null)
            val childCommand = child.info().command().orElse(null)
            return when {
                childCommand == parentCommand -> null
                childCommand == null || File(childCommand).name == LOGIN -> findWindowProgram(child)
                else -> child
            }
        }
    }
}
