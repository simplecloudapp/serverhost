package app.simplecloud.serverhost.runtime.minecraft.plugins.hangar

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

class HangarPluginSourceTest {

    @TempDir
    lateinit var directory: Path

    private val hangar = MockWebServer()

    @AfterTest
    fun stopHangar() {
        hangar.shutdown()
    }

    @Test
    fun `finds Paper plugins for a Purpur server`() {
        hangar.enqueue(
            MockResponse().setBody(versions(hostedVersion("2.0", "2024-02-01"), hostedVersion("1.0", "2024-01-01"))),
        )

        val lookup = source().findRelease(PluginRequest("Example", "1.21", "purpur", "Example"))
        val request = hangar.takeRequest()

        assertEquals(PluginLookup.Found(PluginRelease("https://hangar.test/2.0.jar", "Example-2.0.jar", "2.0")), lookup)
        assertEquals("/api/v1/projects/Example/versions", request.requestUrl?.encodedPath)
        assertEquals("PAPER", request.requestUrl?.queryParameter("platform"))
        assertEquals("1.21", request.requestUrl?.queryParameter("platformVersion"))
        assertEquals(PLUGIN_API_USER_AGENT, request.getHeader("User-Agent"))
    }

    @Test
    fun `skips versions that only link to a file outside Hangar`() {
        val versions = versions(externalVersion("3.0", "2024-03-01"), hostedVersion("2.0", "2024-02-01"))
        hangar.enqueue(MockResponse().setBody(versions))

        val lookup = source().findRelease(PluginRequest("Example", "1.21", "paper", "Example"))

        assertEquals(PluginLookup.Found(PluginRelease("https://hangar.test/2.0.jar", "Example-2.0.jar", "2.0")), lookup)
    }

    @Test
    fun `is not found when every version only links to a file outside Hangar`() {
        hangar.enqueue(MockResponse().setBody(versions(externalVersion("3.0", "2024-03-01"))))

        val lookup = source().findRelease(PluginRequest("Example", "1.21", "paper", "Example"))

        val expected = PluginLookup.Unavailable(
            "Not found: this plugin is only available outside Hangar (project 'Example', platform 'PAPER')",
        )
        assertEquals(expected, lookup)
    }

    @Test
    fun `is unavailable because the project is not found when Hangar answers 404`() {
        hangar.enqueue(MockResponse().setResponseCode(404))

        val lookup = source().findRelease(PluginRequest("NoSuchPlugin", "1.21", "paper", "Example"))

        assertEquals(PluginLookup.Unavailable("Hangar has no project NoSuchPlugin"), lookup)
    }

    @Test
    fun `caches under the mapped software and the Minecraft version`() {
        val purpur = source().cacheFolder(PluginRequest("Example", "1.21", "Purpur", "Example"))
        val anyVersion = source().cacheFolder(PluginRequest("Example", "", "velocity", "Example"))

        assertEquals("paper/1.21", purpur)
        assertEquals("velocity", anyVersion)
    }

    @Test
    fun `is unavailable without a version or a download for the platform`() {
        hangar.enqueue(MockResponse().setBody(versions()))
        hangar.enqueue(MockResponse().setBody(versions(hostedVersion("1.0", "2024-01-01"))))

        val noVersion = source().findRelease(PluginRequest("Example", "1.21", "paper", "Example"))
        val noDownload = source().findRelease(PluginRequest("Example", "", "velocity", "Example"))

        assertIs<PluginLookup.Unavailable>(noVersion)
        val onlyOutsideHangar = PluginLookup.Unavailable(
            "Not found: this plugin is only available outside Hangar (project 'Example', platform 'VELOCITY')",
        )
        assertEquals(onlyOutsideHangar, noDownload)
    }

    @Test
    fun `is unavailable when Hangar names a file with a path`() {
        hangar.enqueue(MockResponse().setBody(versions(hostedVersion("1.0", "2024-01-01", fileName = "../evil.jar"))))

        val lookup = source().findRelease(PluginRequest("Example", "1.21", "paper", "Example"))

        assertIs<PluginLookup.Unavailable>(lookup)
    }

    private fun source(): HangarPluginSource {
        val mappings = directory.resolve("platform-mappings.yml")
        mappings.writeText("platforms:\n  purpur: paper\n")
        return HangarPluginSource(OkHttpClient(), PlatformMapper(mappings.toString()), hangar.url("/api/v1/"))
    }

    private fun versions(vararg versions: String): String = """{"result":[${versions.joinToString(",")}]}"""

    private fun externalVersion(name: String, created: String): String =
        """{"name":"$name","createdAt":"${created}T00:00:00Z",""" +
            """"downloads":{"PAPER":{"externalUrl":"https://github.test/$name.jar"}}}"""

    private fun hostedVersion(name: String, created: String, fileName: String = "Example-$name.jar"): String =
        """{"name":"$name","createdAt":"${created}T00:00:00Z","downloads":{"PAPER":""" +
            """{"downloadUrl":"https://hangar.test/$name.jar","fileInfo":{"name":"$fileName"}}}}"""
}
