package app.simplecloud.serverhost.runtime.update

/**
 * Starts the command that stops and restarts the serverhost, with or without an update.
 * [ConfiguredServerhostRestartLauncher] starts the configured commands; tests replace it.
 */
internal interface ServerhostRestartLauncher {

    /** Starts the update command that updates the serverhost to [updateVersion]; throws if it failed to start. */
    fun startUpdateCommand(updateVersion: String): StartedRestartCommand

    /** Starts the restart command; throws if it failed to start. */
    fun startRestartCommand(): StartedRestartCommand
}
