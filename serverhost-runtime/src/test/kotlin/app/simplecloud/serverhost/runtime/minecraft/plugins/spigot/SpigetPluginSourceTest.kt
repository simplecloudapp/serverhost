package app.simplecloud.serverhost.runtime.minecraft.plugins.spigot

import app.simplecloud.serverhost.runtime.minecraft.plugins.PLUGIN_API_USER_AGENT
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginLookup
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRelease
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRequest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SpigetPluginSourceTest {

    private val spiget = MockWebServer()
    private val source = SpigetPluginSource(OkHttpClient(), spiget.url("/v2/"))

    @AfterTest
    fun stopSpiget() {
        spiget.shutdown()
    }

    @Test
    fun `finds the latest version of a resource and names it after the plugin`() {
        spiget.enqueue(MockResponse().setBody("""{"name":"Essentials","version":{"id":42}}"""))

        val lookup = source.findRelease(PluginRequest("1234", "1.21", "paper", "Essentials"))
        val request = spiget.takeRequest()

        val downloadUrl = spiget.url("/v2/resources/1234/download").toString()
        assertEquals(PluginLookup.Found(PluginRelease(downloadUrl, "essentials.jar", "42")), lookup)
        assertEquals("/v2/resources/1234", request.path)
        assertEquals(PLUGIN_API_USER_AGENT, request.getHeader("User-Agent"))
    }

    @Test
    fun `refuses a resource ID that isn't a number without asking Spiget`() {
        val lookup = source.findRelease(PluginRequest("essentials", "", "paper", "Essentials"))

        assertEquals(PluginLookup.Invalid("Invalid Spigot resource ID: essentials for plugin Essentials"), lookup)
        assertEquals(0, spiget.requestCount)
    }

    @Test
    fun `is unavailable when Spiget fails`() {
        spiget.enqueue(MockResponse().setResponseCode(404))
        spiget.enqueue(MockResponse().setBody("not json"))

        val notFound = source.findRelease(PluginRequest("1234", "", "paper", "Essentials"))
        val garbage = source.findRelease(PluginRequest("1234", "", "paper", "Essentials"))

        assertIs<PluginLookup.Unavailable>(notFound)
        assertIs<PluginLookup.Unavailable>(garbage)
        assertEquals(2, spiget.requestCount)
    }

    // The release is named after the plugin.
    @Test
    fun `is unavailable for a plugin whose name has a path`() {
        spiget.enqueue(MockResponse().setBody("""{"name":"Essentials","version":{"id":42}}"""))

        val lookup = source.findRelease(PluginRequest("1234", "", "paper", "../Essentials"))

        assertIs<PluginLookup.Unavailable>(lookup)
    }

    @Test
    fun `caches under the server software without a Minecraft version`() {
        val folder = source.cacheFolder(PluginRequest("1234", "1.21", "purpur", "Essentials"))

        assertEquals("purpur", folder)
    }
}
