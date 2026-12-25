package app.simplecloud.serverhost.runtime

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val FIRST_RETRY_DELAY = 1.seconds
private val MAX_RETRY_DELAY = 30.seconds

/**
 * Delays between attempts to reach something: one second, then twice the previous delay, up to 30 seconds. It never
 * ends, so that a caller can retry for as long as the other side stays unreachable.
 */
internal fun createRetryDelays(): Iterator<Duration> {
    val retryDelays = generateSequence(FIRST_RETRY_DELAY, ::doubleUpToMaxRetryDelay)
    return retryDelays.iterator()
}

private fun doubleUpToMaxRetryDelay(retryDelay: Duration): Duration {
    val doubledDelay = retryDelay * 2
    return doubledDelay.coerceAtMost(MAX_RETRY_DELAY)
}
