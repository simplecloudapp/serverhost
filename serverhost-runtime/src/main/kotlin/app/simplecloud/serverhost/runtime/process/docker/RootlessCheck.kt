package app.simplecloud.serverhost.runtime.process.docker

/**
 * What `docker info` says about whether the Docker daemon runs rootless. An answer without security options is kept
 * apart from a failed check, so the warning can name its cause.
 */
internal sealed interface RootlessCheck {

    data object Rootless : RootlessCheck

    data object NotRootless : RootlessCheck

    /**
     * `docker info` has no `SecurityOptions`, as under Podman.
     */
    data object NoSecurityOptions : RootlessCheck

    data class Failed(val reason: String) : RootlessCheck
}
