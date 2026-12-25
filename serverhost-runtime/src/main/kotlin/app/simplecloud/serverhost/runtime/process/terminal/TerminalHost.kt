package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.LaunchFailure
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.ProcessHost
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.process.RunningProcess
import app.simplecloud.serverhost.runtime.process.Runtime
import org.apache.logging.log4j.LogManager
import java.io.File
import java.io.IOException
import java.nio.file.Path

/**
 * Runs processes on this machine in a screen or tmux session named after [LaunchSpec.name], in the working directory
 * and with the environment of the spec. Ports are not published (the process binds them itself) and memory limits are
 * not applied.
 *
 * For [Runtime.Java] the session's `PATH` starts with the `bin` directory of an installed JDK of that version, and
 * `JAVA_HOME` points at that JDK.
 *
 * @param findJava the `java` executable for a major version, `null` if that version isn't installed
 * @param serverhostPath the serverhost's own `PATH`, which sessions extend
 */
class TerminalHost(
    // `null` when neither screen nor tmux is installed: starts fail then, but recovered processes can still be stopped.
    private val multiplexer: TerminalMultiplexer?,
    private val findJava: (version: String) -> String?,
    private val serverhostPath: String = System.getenv("PATH").orEmpty(),
) : ProcessHost {

    override val type = DeploymentType.LOCAL

    override val platform = Platform.detectCurrent()

    // Only a session this start created is killed when the start fails: one that existed before fails the start.
    @Suppress("TooGenericExceptionCaught") // whatever keeps the session from being attached, it must not keep running
    override fun start(spec: LaunchSpec): RunningProcess {
        val installedMultiplexer = multiplexer
            ?: throw LaunchFailure(LaunchFailure.FAILED_TO_START, MISSING_MULTIPLEXER_MESSAGE)
        val runtimeEnvironment = buildRuntimeEnvironment(spec.program.runtime)
        val environment = spec.environment + runtimeEnvironment
        startNewSession(installedMultiplexer, spec, environment)
        return try {
            attach(installedMultiplexer, spec.name)
        } catch (exception: Exception) {
            killFailedSession(installedMultiplexer, spec.name, "attaching to its process", exception)
            throw exception
        }
    }

    // The ID is the PID that [attach] recorded.
    override fun recover(name: String, ref: ProcessRef): RunningProcess {
        val recordedPid = ref.id.toLongOrNull()
        val pid = requireNotNull(recordedPid) { "Processes in screen/tmux sessions are recorded by PID, got $ref" }
        val handle: ProcessHandle? = ProcessHandle.of(pid).orElse(null)
        val recordedProcess = when {
            handle == null -> {
                logger.info("Process $pid of $name does not exist anymore")
                null
            }

            !handle.isAlive -> {
                logger.info("Process $pid of $name is not alive anymore")
                null
            }

            readStartTime(handle) != ref.startedAt -> {
                logger.info("Process $pid of $name has a different start time, so it is another process")
                null
            }

            else -> handle
        }
        // Records of earlier serverhosts on screen hold the session's SCREEN process. Its program is tracked instead,
        // so a stop reaches the program; the ref stays the recorded one, which leads to the program again the same way.
        val program = when (recordedProcess) {
            null -> null
            else -> ScreenMultiplexer.findProgramIfScreen(recordedProcess)
        }
        return TerminalProcess(name, program, ref, multiplexer)
    }

    private fun buildRuntimeEnvironment(runtime: Runtime): Map<String, String> = when (runtime) {
        Runtime.None -> emptyMap()
        is Runtime.Java -> buildJavaEnvironment(runtime.version)
    }

    private fun buildJavaEnvironment(version: String): Map<String, String> {
        val java = findJava(version)
            ?: throw LaunchFailure(LaunchFailure.FAILED_TO_START, "Java executable not found for version $version")
        // The real location, so `bin` and `JAVA_HOME` belong to the JDK and not to a link such as /usr/bin/java.
        val javaBin = Path.of(java).toRealPath().parent
        val javaHome = javaBin.parent
        val pathEntries = listOf(javaBin.toString(), serverhostPath).filter { it.isNotEmpty() }
        val path = pathEntries.joinToString(File.pathSeparator)
        return mapOf("PATH" to path, "JAVA_HOME" to javaHome.toString())
    }

    // Fails if a session of that name exists: it belongs to another process (an untracked server, another
    // serverhost's), which must keep running, and screen would even start a second session of that name. A start that
    // failed or timed out may still have created the new session, so it is killed then.
    @Suppress("TooGenericExceptionCaught") // whatever keeps the new session from starting, it must not keep running
    private fun startNewSession(multiplexer: TerminalMultiplexer, spec: LaunchSpec, environment: Map<String, String>) {
        val sessionName = spec.name
        val sessionExists = try {
            multiplexer.sessionExists(sessionName)
        } catch (e: IOException) {
            val message = "Failed to check for an existing ${multiplexer.name} session $sessionName: ${e.message}"
            throw LaunchFailure(LaunchFailure.FAILED_TO_START, message, e)
        }
        if (sessionExists) {
            val message = "A ${multiplexer.name} session named $sessionName already exists"
            throw LaunchFailure(LaunchFailure.FAILED_TO_START, message)
        }

        val workingDirectory = spec.workingDirectory.toFile()
        val sessionCommand = buildSessionCommand(spec.program.command)
        try {
            logger.debug("Starting {} using {} in {}", sessionName, multiplexer.name, workingDirectory.absolutePath)
            multiplexer.startDetached(sessionName, sessionCommand, workingDirectory, environment)
        } catch (e: IOException) {
            val message = "Failed to start a ${multiplexer.name} session for $sessionName: ${e.message}"
            val failure = LaunchFailure(LaunchFailure.FAILED_TO_START, message, e)
            killFailedSession(multiplexer, sessionName, "starting it", failure)
            throw failure
        } catch (exception: Exception) {
            killFailedSession(multiplexer, sessionName, "starting it", exception)
            throw exception
        }
    }

    private fun attach(multiplexer: TerminalMultiplexer, sessionName: String): RunningProcess {
        val pid = waitForSessionPid(multiplexer, sessionName)
            ?: throw LaunchFailure(LaunchFailure.FAILED_TO_START, "Failed to find the process of $sessionName")
        val handle = ProcessHandle.of(pid).orElseThrow {
            LaunchFailure(LaunchFailure.FAILED_TO_START, "Process $pid of $sessionName disappeared right after start")
        }
        val startedAt = handle.info().startInstant().get().toEpochMilli()
        return TerminalProcess(sessionName, handle, ProcessRef(pid.toString(), startedAt), multiplexer)
    }

    // A session that can't be tracked would keep running untracked. [failedStep] names the step that failed.
    @Suppress("TooGenericExceptionCaught") // a failed kill is kept with the start failure, whatever it was
    private fun killFailedSession(
        multiplexer: TerminalMultiplexer,
        sessionName: String,
        failedStep: String,
        cause: Throwable,
    ) {
        val killed = try {
            multiplexer.killSession(sessionName)
        } catch (exception: Exception) {
            cause.addSuppressed(exception)
            false
        }
        when {
            killed -> logger.warn("Killed session $sessionName because $failedStep failed")
            else -> logger.error("Failed to kill session $sessionName after $failedStep failed, if it exists")
        }
    }

    // The session runs the command with `sh -c`. `exec` replaces that shell, so the program runs in the session's
    // process (tmux's pane, screen's window) instead of a child of the shell, and single quotes pass every argument
    // unchanged.
    private fun buildSessionCommand(argv: List<String>): String {
        val quotedArguments = argv.map(::quoteForShell)
        return "exec " + quotedArguments.joinToString(" ")
    }

    // A single quote itself is closed, escaped and reopened.
    private fun quoteForShell(argument: String): String {
        val escaped = argument.replace("'", "'\\''")
        return "'$escaped'"
    }

    private fun waitForSessionPid(multiplexer: TerminalMultiplexer, sessionName: String): Long? {
        repeat(PID_LOOKUP_ATTEMPTS) { attempt ->
            Thread.sleep(PID_LOOKUP_INTERVAL_MILLIS)
            val pid = multiplexer.findProcessPid(sessionName)
            if (pid != null) {
                logger.info("Found PID $pid of $sessionName")
                return pid
            }
            logger.warn("PID of $sessionName not found yet, retrying... (${attempt + 1}/$PID_LOOKUP_ATTEMPTS)")
        }
        return null
    }

    // `null` if the system doesn't report it.
    private fun readStartTime(process: ProcessHandle): Long? {
        val startInstant = process.info().startInstant()
        return when {
            startInstant.isPresent -> startInstant.get().toEpochMilli()
            else -> null
        }
    }

    private companion object {
        private val logger = LogManager.getLogger(TerminalHost::class.java)
        private const val PID_LOOKUP_ATTEMPTS = 10
        private const val PID_LOOKUP_INTERVAL_MILLIS = 100L

        private val MISSING_MULTIPLEXER_MESSAGE = """
            No terminal multiplexer is available on this system.
            Please install one of: screen or tmux

            Installation examples:
            - Ubuntu/Debian: sudo apt-get install screen
            - Ubuntu/Debian: sudo apt-get install tmux
        """.trimIndent()
    }
}
