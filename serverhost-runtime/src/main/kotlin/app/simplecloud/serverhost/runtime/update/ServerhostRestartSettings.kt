package app.simplecloud.serverhost.runtime.update

import kotlin.time.Duration

/**
 * How the serverhost starts and watches the command that stops and restarts it: the update command when the controller
 * reports a new version, the restart command when the controller requests a restart.
 *
 * @param updateCommand the command that updates and restarts the serverhost
 * @param restartCommand the command that restarts the serverhost without updating it or stopping its servers
 * @param startupGracePeriod how long a command may run before the serverhost assumes it started; a detached session of
 * the command that isn't found yet counts as ended only after this period
 * @param maxDuration how long either command may run before the serverhost ends it as stuck; longer than zero
 */
data class ServerhostRestartSettings(
    val updateCommand: String,
    val restartCommand: String,
    val startupGracePeriod: Duration,
    val maxDuration: Duration,
) {

    companion object {
        // `simplecloud`, not `sc`: the CLI installs both names for one binary, and on Linux `sc` can be another
        // program, such as Debian's spreadsheet in /usr/bin/sc.
        const val DEFAULT_UPDATE_COMMAND: String = "simplecloud restart --update --no-stop-servers"

        // Naming the serverhost keeps the CLI from also restarting the other startable components it installed.
        // --no-update skips the CLI's update prompt, which would wait forever in a detached session.
        const val DEFAULT_RESTART_COMMAND: String = "simplecloud restart serverhost --no-update --no-stop-servers"
    }
}
