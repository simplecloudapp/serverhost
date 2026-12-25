package app.simplecloud.serverhost.runtime.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ParsedVersionTest {

    @Test
    fun `parses core and pre-release parts`() {
        assertEquals(ParsedVersion(listOf(0, 0, 1), listOf("beta", "93")), ParsedVersion.parse(" v0.0.1-beta.93 "))
        assertEquals(ParsedVersion(listOf(1, 2), emptyList()), ParsedVersion.parse("1.2"))
        assertEquals(ParsedVersion(listOf(1), listOf("rc-1")), ParsedVersion.parse("1-rc-1"))
    }

    @Test
    fun `rejects versions it cannot read`() {
        assertNull(ParsedVersion.parse(""))
        assertNull(ParsedVersion.parse("v"))
        assertNull(ParsedVersion.parse("1.x.0"))
        assertNull(ParsedVersion.compare("latest", "1.0.0"))
        assertNull(ParsedVersion.compare("1.0.0", "latest"))
    }

    @Test
    fun `compares core versions numerically and pads missing parts with zero`() {
        assertEquals(0, ParsedVersion.compare("1.0", "1.0.0"))
        assertEquals(1, ParsedVersion.compare("1.10.0", "1.9.0"))
        assertEquals(-1, ParsedVersion.compare("1.9.0", "1.10.0"))
        assertEquals(1, ParsedVersion.compare("2", "1.99.99"))
    }

    @Test
    fun `a release is newer than its pre-releases`() {
        assertEquals(1, ParsedVersion.compare("0.0.1", "0.0.1-beta.93"))
        assertEquals(-1, ParsedVersion.compare("0.0.1-beta.93", "0.0.1"))
        assertEquals(0, ParsedVersion.compare("0.0.1-beta.93", "v0.0.1-beta.93"))
    }

    @Test
    fun `compares pre-release parts numerically, numbers before words, longer after shorter`() {
        assertEquals(1, ParsedVersion.compare("0.0.1-beta.100", "0.0.1-beta.93"))
        assertEquals(-1, ParsedVersion.compare("0.0.1-1", "0.0.1-beta"))
        assertEquals(1, ParsedVersion.compare("0.0.1-beta", "0.0.1-1"))
        assertEquals(-1, ParsedVersion.compare("0.0.1-alpha", "0.0.1-beta"))
        assertEquals(-1, ParsedVersion.compare("0.0.1-beta", "0.0.1-beta.1"))
        assertEquals(1, ParsedVersion.compare("0.0.1-beta.1", "0.0.1-beta"))
    }
}
