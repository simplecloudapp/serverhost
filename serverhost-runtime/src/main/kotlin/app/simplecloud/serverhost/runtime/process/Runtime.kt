package app.simplecloud.serverhost.runtime.process

/**
 * What a [Program] needs besides its own files. Each host provides it in its own way.
 */
sealed interface Runtime {

    /**
     * Nothing beyond the operating system.
     */
    data object None : Runtime

    /**
     * `java` of major version [version] is on `PATH`.
     */
    data class Java(val version: String) : Runtime
}
