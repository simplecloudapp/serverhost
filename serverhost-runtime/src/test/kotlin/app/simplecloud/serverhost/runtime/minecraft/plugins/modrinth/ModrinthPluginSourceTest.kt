package app.simplecloud.serverhost.runtime.minecraft.plugins.modrinth

import app.simplecloud.serverhost.runtime.minecraft.PlatformMapper
import app.simplecloud.serverhost.runtime.minecraft.plugins.PLUGIN_API_USER_AGENT
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginLookup
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRelease
import app.simplecloud.serverhost.runtime.minecraft.plugins.PluginRequest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ModrinthPluginSourceTest {

    @TempDir
    lateinit var directory: Path

    private val modrinth = MockWebServer()

    @AfterTest
    fun stopModrinth() {
        modrinth.shutdown()
    }

    @Test
    fun `asks for the mapped loader and the game version and picks the newest release's primary file`() {
        modrinth.enqueue(
            MockResponse().setBody(
                "[" +
                    version("2.0-beta", "beta", "2024-03-01", file("beta.jar", primary = true)) + "," +
                    version(
                        "1.1",
                        "release",
                        "2024-02-01",
                        file("extra.jar", primary = false),
                        file("Plugin.jar", primary = true),
                    ) +
                    "," +
                    version("1.0", "release", "2024-01-01", file("old.jar", primary = true)) +
                    "]",
            ),
        )

        val lookup = source().findRelease(PluginRequest("my plugin", "1.21", "Purpur", "Plugin"))
        val request = modrinth.takeRequest()

        assertEquals(PluginLookup.Found(PluginRelease("https://cdn.test/Plugin.jar", "Plugin.jar", "1.1")), lookup)
        assertEquals("/v2/project/my%20plugin/version", request.requestUrl?.encodedPath)
        assertEquals("""["paper"]""", request.requestUrl?.queryParameter("loaders"))
        assertEquals("""["1.21"]""", request.requestUrl?.queryParameter("game_versions"))
        assertEquals(PLUGIN_API_USER_AGENT, request.getHeader("User-Agent"))
    }

    @Test
    fun `asks for any game version when the Minecraft version is empty`() {
        modrinth.enqueue(MockResponse().setBody("[]"))

        val lookup = source().findRelease(PluginRequest("proxy-plugin", "", "velocity", "ProxyPlugin"))
        val request = modrinth.takeRequest()

        assertIs<PluginLookup.Unavailable>(lookup)
        assertEquals(null, request.requestUrl?.queryParameter("game_versions"))
    }

    @Test
    fun `is unavailable when Modrinth fails or names an unsafe file`() {
        modrinth.enqueue(MockResponse().setResponseCode(503))
        modrinth.enqueue(
            MockResponse().setBody(
                "[" + version("1.0", "release", "2024-01-01", file("../evil.jar", primary = true)) + "]",
            ),
        )

        val failed = source().findRelease(PluginRequest("plugin", "1.21", "paper", "Plugin"))
        val unsafe = source().findRelease(PluginRequest("plugin", "1.21", "paper", "Plugin"))

        assertIs<PluginLookup.Unavailable>(failed)
        assertIs<PluginLookup.Unavailable>(unsafe)
    }

    @Test
    fun `is unavailable because the project is not found when Modrinth answers 404`() {
        modrinth.enqueue(MockResponse().setResponseCode(404))

        val lookup = source().findRelease(PluginRequest("no-such-plugin", "1.21", "paper", "Plugin"))

        assertEquals(PluginLookup.Unavailable("Modrinth has no project no-such-plugin"), lookup)
    }

    @Test
    fun `refuses an unknown server software without asking Modrinth`() {
        val lookup = source().findRelease(PluginRequest("plugin", "1.21", "", "Plugin"))

        val expected = PluginLookup.Invalid(
            "The server software is unknown, so no Modrinth version can be picked for plugin Plugin",
        )
        assertEquals(expected, lookup)
        assertEquals(0, modrinth.requestCount)
    }

    @Test
    fun `caches under the mapped loader and the Minecraft version`() {
        val purpur = source().cacheFolder(PluginRequest("plugin", "1.21", "Purpur", "Plugin"))
        val anyVersion = source().cacheFolder(PluginRequest("plugin", "", "velocity", "Plugin"))

        assertEquals("paper/1.21", purpur)
        assertEquals("velocity", anyVersion)
    }

    private fun source(): ModrinthPluginSource {
        val mappings = directory.resolve("platform-mappings.yml")
        mappings.writeText("platforms:\n  purpur: paper\n")
        return ModrinthPluginSource(OkHttpClient(), PlatformMapper(mappings.toString()), modrinth.url("/v2/"))
    }

    private fun version(number: String, type: String, published: String, vararg files: String): String =
        """{"name":"v$number","version_number":"$number","version_type":"$type",""" +
            """"date_published":"${published}T00:00:00Z","files":[${files.joinToString(",")}]}"""

    private fun file(name: String, primary: Boolean): String =
        """{"url":"https://cdn.test/$name","filename":"$name","primary":$primary}"""
}
