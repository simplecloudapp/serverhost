package app.simplecloud.serverhost.runtime.process

import java.util.concurrent.CompletableFuture

/**
 * A process started (or recovered) by a [ProcessHost].
 */
interface RunningProcess {

    /**
     * Identifies the process across serverhost restarts; store it to [ProcessHost.recover] the process later.
     */
    val ref: ProcessRef

    /**
     * Completes when the process exits, with its exit code if the host knows it.
     */
    val exit: CompletableFuture<Int?>

    /**
     * Asks the process to stop; [exit] completes once it has. Returns `false` if the host knows it had already exited;
     * hosts that can't tell (Docker) return `true`.
     */
    fun stop(): Boolean

    /**
     * Removes what the host created for the process, such as a Docker container. Call it after [exit].
     */
    fun remove()
}
