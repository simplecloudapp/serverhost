package app.simplecloud.serverhost.runtime

import app.simplecloud.serverhost.runtime.process.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SupportedPlatformsTest {

    @Test
    fun `refuses Windows and names where the serverhost runs instead`() {
        val reason = findUnsupportedPlatformReason(Platform("windows", "amd64"))

        assertEquals("Windows is not supported; run the serverhost on Linux or macOS, or in WSL", reason)
    }

    @Test
    fun `runs on Linux and macOS`() {
        assertNull(findUnsupportedPlatformReason(Platform("linux", "amd64")))
        assertNull(findUnsupportedPlatformReason(Platform("darwin", "arm64")))
    }
}
