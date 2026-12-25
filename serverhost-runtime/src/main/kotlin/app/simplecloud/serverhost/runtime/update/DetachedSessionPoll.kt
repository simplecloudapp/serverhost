package app.simplecloud.serverhost.runtime.update

/**
 * What the polls of the detached session of an update or restart command have seen so far, so that a session that a
 * single poll misses doesn't count as ended.
 *
 * @param sessionDetected whether any poll found the session
 * @param consecutiveMisses how many polls in a row did not find the session
 */
internal data class DetachedSessionPoll(
    val sessionDetected: Boolean = false,
    val consecutiveMisses: Int = 0,
) {

    fun next(sessionFound: Boolean): DetachedSessionPoll = when {
        sessionFound -> DetachedSessionPoll(sessionDetected = true, consecutiveMisses = 0)
        else -> copy(consecutiveMisses = consecutiveMisses + 1)
    }

    /**
     * Whether the session is gone: the last [MISS_THRESHOLD] polls in a row missed it, and it was seen before or the
     * startup grace period has passed. Misses before the end of the grace period count too, so a session that never
     * appears is lost at the first poll after the grace period once [MISS_THRESHOLD] polls have missed it.
     */
    fun isLost(pastStartupDeadline: Boolean): Boolean {
        val pastStartupGrace = sessionDetected || pastStartupDeadline
        return pastStartupGrace && consecutiveMisses >= MISS_THRESHOLD
    }

    private companion object {
        const val MISS_THRESHOLD = 3
    }
}
