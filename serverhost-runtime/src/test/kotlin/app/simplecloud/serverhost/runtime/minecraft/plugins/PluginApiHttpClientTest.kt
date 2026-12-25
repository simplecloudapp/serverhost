package app.simplecloud.serverhost.runtime.minecraft.plugins

import kotlin.test.Test
import kotlin.test.assertEquals

class PluginApiHttpClientTest {

    @Test
    fun `plugin repository requests time out after five seconds`() {
        val client = pluginApiHttpClient()

        assertEquals(5_000, client.connectTimeoutMillis)
        assertEquals(5_000, client.readTimeoutMillis)
        assertEquals(5_000, client.writeTimeoutMillis)
    }
}
