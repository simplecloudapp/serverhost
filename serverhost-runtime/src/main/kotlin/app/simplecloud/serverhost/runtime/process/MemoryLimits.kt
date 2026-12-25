package app.simplecloud.serverhost.runtime.process

/**
 * How much memory a process may use, in megabytes.
 *
 * @property limitMegabytes hard limit
 * @property reservationMegabytes soft limit, kept free for the process when memory gets scarce
 */
data class MemoryLimits(
    val limitMegabytes: Int,
    val reservationMegabytes: Int,
)
