package app.simplecloud.serverhost.runtime.process.terminal

import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runs the session command with `sh -c` like screen and tmux do (unless [runsCommands] is off), reports [pid] as the
 * session's process and records started sessions with their command and environment, and killed sessions. Killing a
 * session throws when [killFails] is set; starting one throws like a tmux timeout when [startFails] is set. The
 * [existingSessions] exist before any start. Asking whether a session exists throws, as when `screen -ls` times out,
 * when [sessionCheckFails] is set.
 */
class FakeTerminalMultiplexer(
    private val pid: Long?,
    private val killFails: Boolean = false,
    private val runsCommands: Boolean = true,
    private val startFails: Boolean = false,
    private val existingSessions: Set<String> = emptySet(),
    private val sessionCheckFails: Boolean = false,
) : TerminalMultiplexer {

    val killedSessions = CopyOnWriteArrayList<String>()
    val startedSessions = CopyOnWriteArrayList<StartedSession>()

    override val name = "fake"

    override fun isAvailable() = true

    override fun startDetached(
        sessionName: String,
        command: String,
        workingDir: File,
        environment: Map<String, String>,
    ) {
        if (startFails) throw IOException("fake did not create the session $sessionName in time")
        startedSessions += StartedSession(sessionName, command, environment)
        val sessionCommand = when {
            runsCommands -> listOf("sh", "-c", command)
            else -> listOf("true")
        }
        val builder = ProcessBuilder(sessionCommand).directory(workingDir)
        builder.environment().putAll(environment)
        builder.start()
    }

    override fun buildAttachCommand(sessionName: String) = "fake attach $sessionName"

    override fun sessionExists(sessionName: String): Boolean {
        if (sessionCheckFails) throw IOException("fake -ls did not finish within 5s")
        return sessionName in existingSessions
    }

    override fun findProcessPid(sessionName: String) = pid

    override fun killSession(sessionName: String): Boolean {
        killedSessions += sessionName
        check(!killFails) { "kill failed" }
        return true
    }

    data class StartedSession(
        val name: String,
        val command: String,
        val environment: Map<String, String>,
    )
}
