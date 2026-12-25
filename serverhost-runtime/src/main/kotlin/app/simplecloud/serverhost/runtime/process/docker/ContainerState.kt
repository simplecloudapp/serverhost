package app.simplecloud.serverhost.runtime.process.docker

/**
 * Whether a container runs, as `docker inspect` answers it, so a query that failed isn't taken for a stopped
 * container.
 */
internal enum class ContainerState {
    RUNNING,

    /**
     * Created or exited, or the container doesn't exist.
     */
    NOT_RUNNING,

    /**
     * Docker couldn't be asked, or gave an answer that is neither.
     */
    UNKNOWN,
}
