package app.simplecloud.serverhost.runtime.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DetachedSessionPollTest {

    @Test
    fun `counts consecutive misses and resets them when the session is found`() {
        val missedTwice = DetachedSessionPoll().next(sessionFound = false).next(sessionFound = false)
        assertEquals(DetachedSessionPoll(sessionDetected = false, consecutiveMisses = 2), missedTwice)

        val found = missedTwice.next(sessionFound = true)
        assertEquals(DetachedSessionPoll(sessionDetected = true, consecutiveMisses = 0), found)
        assertEquals(
            DetachedSessionPoll(sessionDetected = true, consecutiveMisses = 1),
            found.next(sessionFound = false),
        )
    }

    @Test
    fun `a session that was never seen is only lost after the startup deadline`() {
        val missedThrice = DetachedSessionPoll(consecutiveMisses = 3)

        assertFalse(missedThrice.isLost(pastStartupDeadline = false))
        assertTrue(missedThrice.isLost(pastStartupDeadline = true))
    }

    @Test
    fun `a seen session is lost after three misses in a row`() {
        val seen = DetachedSessionPoll().next(sessionFound = true)
        val missedTwice = seen.next(sessionFound = false).next(sessionFound = false)

        assertFalse(missedTwice.isLost(pastStartupDeadline = false))
        assertTrue(missedTwice.next(sessionFound = false).isLost(pastStartupDeadline = false))
    }
}
