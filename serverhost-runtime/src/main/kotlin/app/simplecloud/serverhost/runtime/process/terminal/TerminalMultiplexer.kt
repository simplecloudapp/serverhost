package app.simplecloud.serverhost.runtime.process.terminal

import java.io.File

/**
 * A terminal multiplexer (screen, tmux) that runs commands in detached sessions, which outlive the serverhost.
 */
interface TerminalMultiplexer {

    val name: String

    fun isAvailable(): Boolean

    /**
     * Starts a detached session named [sessionName] that runs `sh -c <command>` in [workingDir] with [environment], and
     * returns once the session exists. Throws an [java.io.IOException] if the multiplexer reports a failure or doesn't
     * answer in time; the session may exist anyway then.
     */
    fun startDetached(sessionName: String, command: String, workingDir: File, environment: Map<String, String>)

    /**
     * The command with which a user attaches to the session [sessionName], to watch what runs in it.
     */
    fun buildAttachCommand(sessionName: String): String

    /**
     * Whether a session named exactly [sessionName] exists. Throws an [java.io.IOException] if that can't be found
     * out.
     */
    fun sessionExists(sessionName: String): Boolean

    /**
     * The PID of the program that the session [sessionName] (exact name) runs, or `null` if there is none or it can't
     * be found.
     */
    fun findProcessPid(sessionName: String): Long?

    /**
     * Ends the session [sessionName] (exact name); `false` if it couldn't.
     */
    fun killSession(sessionName: String): Boolean
}
