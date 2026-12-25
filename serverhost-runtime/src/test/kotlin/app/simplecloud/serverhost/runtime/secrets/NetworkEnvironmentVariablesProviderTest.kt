package app.simplecloud.serverhost.runtime.secrets

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class NetworkEnvironmentVariablesProviderTest {

    @Test
    fun `caches values independently of workflow node edits and refreshes updates and deletions`() {
        val time = TestTimeSource()
        var calls = 0
        var variables = mapOf("HOST" to "first", "EMPTY" to "")
        val provider = NetworkEnvironmentVariablesProvider(
            networkId = NETWORK_ID,
            gateway = {
                calls++
                variables
            },
            cacheTtl = 100.milliseconds,
            timeSource = time,
        )

        val first = provider.contextNode()
        assertEquals("first", first.node("HOST").string)
        assertEquals("", first.node("EMPTY").string)
        first.node("HOST").set("workflow edit")
        variables = mapOf("HOST" to "second")
        time += 99.milliseconds
        assertEquals("first", provider.contextNode().node("HOST").string)
        assertEquals(1, calls)

        time += 1.milliseconds
        assertEquals("second", provider.contextNode().node("HOST").string)
        assertNull(provider.contextNode().node("EMPTY").string)
        assertEquals(2, calls)

        variables = emptyMap()
        time += 100.milliseconds
        assertNull(provider.contextNode().node("HOST").string)
        assertEquals(3, calls)
    }

    @Test
    fun `adds the network ID over a network variable of the same name, even before the variables load`() {
        val time = TestTimeSource()
        var calls = 0
        val provider = NetworkEnvironmentVariablesProvider(
            networkId = NETWORK_ID,
            gateway = {
                calls++
                check(calls > 1) { "controller unavailable" }
                mapOf("SIMPLECLOUD_NETWORK_ID" to "set by the network")
            },
            failureRetryDelay = 50.milliseconds,
            timeSource = time,
        )

        val beforeLoad = provider.contextNode()
        time += 50.milliseconds
        val afterLoad = provider.contextNode()

        assertEquals(NETWORK_ID, beforeLoad.node("SIMPLECLOUD_NETWORK_ID").string)
        assertEquals(NETWORK_ID, afterLoad.node("SIMPLECLOUD_NETWORK_ID").string)
        assertEquals(2, calls)
    }

    @Test
    fun `failed refresh retains previous values and backs off before recovery`() {
        val time = TestTimeSource()
        var calls = 0
        var fail = false
        val provider = NetworkEnvironmentVariablesProvider(
            networkId = NETWORK_ID,
            gateway = {
                calls++
                check(!fail) { "controller unavailable" }
                mapOf("HOST" to "host-$calls")
            },
            cacheTtl = 100.milliseconds,
            failureRetryDelay = 50.milliseconds,
            timeSource = time,
        )
        assertEquals("host-1", provider.contextNode().node("HOST").string)

        time += 100.milliseconds
        fail = true
        assertEquals("host-1", provider.contextNode().node("HOST").string)
        assertEquals(2, calls)
        time += 49.milliseconds
        fail = false
        assertEquals("host-1", provider.contextNode().node("HOST").string)
        assertEquals(2, calls)

        time += 1.milliseconds
        assertEquals("host-3", provider.contextNode().node("HOST").string)
    }

    @Test
    fun `initial failure retries without requiring a shared private key`() {
        val time = TestTimeSource()
        var calls = 0
        val provider = NetworkEnvironmentVariablesProvider(
            networkId = NETWORK_ID,
            gateway = {
                calls++
                check(calls > 1) { "controller unavailable" }
                mapOf("HOST" to "available")
            },
            failureRetryDelay = 50.milliseconds,
            timeSource = time,
        )
        assertNull(provider.contextNode().node("HOST").string)
        time += 49.milliseconds
        assertNull(provider.contextNode().node("HOST").string)
        assertEquals(1, calls)
        time += 1.milliseconds
        assertEquals("available", provider.contextNode().node("HOST").string)
    }

    private companion object {
        const val NETWORK_ID = "network-a"
    }
}
