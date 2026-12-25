package app.simplecloud.serverhost.runtime.process

/**
 * Where a process runs. The names are stored in process records, so they must not change.
 */
enum class DeploymentType {

    /**
     * In a screen or tmux session on this machine ([app.simplecloud.serverhost.runtime.process.terminal.TerminalHost]).
     */
    LOCAL,

    /**
     * In a Docker container ([app.simplecloud.serverhost.runtime.process.docker.DockerHost]).
     */
    DOCKER,
}
