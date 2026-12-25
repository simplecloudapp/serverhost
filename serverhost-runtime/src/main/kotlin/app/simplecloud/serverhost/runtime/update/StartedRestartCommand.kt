package app.simplecloud.serverhost.runtime.update

/**
 * An update or restart command that has started. It exists so that [ServerhostRestartCoordinator] can wait for the end
 * of the command without knowing whether it runs as a child process or in a detached session.
 */
internal interface StartedRestartCommand {

    /**
     * Suspends until the command has ended, as far as the serverhost can tell. A command that still runs after the
     * maximum duration is ended first; this returns then even if ending it failed.
     */
    suspend fun awaitEnd()
}
