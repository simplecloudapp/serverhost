package app.simplecloud.serverhost.runtime.process

/**
 * Where processes run: a screen/tmux session on this machine, a Docker container, ... Every host takes the same
 * [LaunchSpec] and turns its [Program] into what it runs itself.
 */
interface ProcessHost {

    val type: DeploymentType

    /**
     * The platform the processes run on, so callers can put binaries built for it into the working directory.
     */
    val platform: Platform

    /**
     * Starts the process described by [spec] in its existing working directory. Throws [LaunchFailure] (or any other
     * exception) when it can't be started; the host then tries to remove what this start created (a session, a
     * container), and never removes what existed before. A program that exits right away counts as failed to start,
     * so hosts are meant for long-running processes.
     */
    fun start(spec: LaunchSpec): RunningProcess

    /**
     * Re-attaches to a process started before a serverhost restart. The returned process may already have exited.
     */
    fun recover(name: String, ref: ProcessRef): RunningProcess
}
