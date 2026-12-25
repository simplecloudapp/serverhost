package app.simplecloud.serverhost.shared.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpPolicyTest {

    @Test
    fun `trusted hosts match case-insensitively and with IPv6 brackets`() {
        val policy = HttpPolicy(trustedHosts = setOf(" Mirror.Internal ", "[::1]"))

        assertTrue(policy.isTrusted("mirror.internal"))
        assertTrue(policy.isTrusted("::1"))
        assertFalse(policy.isTrusted("evil.example"))
        assertFalse(policy.isTrusted("mirror.internal.evil.example"))
    }

    @Test
    fun `parses comma-separated trusted hosts`() {
        assertEquals(setOf("mirror.internal", "10.0.0.5"), HttpPolicy.parseTrustedHosts(" mirror.internal, ,10.0.0.5,"))
        assertEquals(emptySet(), HttpPolicy.parseTrustedHosts(""))
    }
}
