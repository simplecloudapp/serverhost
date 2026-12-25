package app.simplecloud.serverhost.runtime.process

/**
 * What a [ProcessHost] needs to find a process again after a serverhost restart, so callers can store it without
 * knowing the host: each host gives [id] its own meaning (a PID on this machine, a container ID) and reads it back
 * itself.
 *
 * @property startedAt epoch milliseconds the process started at; it tells a process apart from a later one that reused
 * its ID
 */
data class ProcessRef(
    val id: String,
    val startedAt: Long,
)
