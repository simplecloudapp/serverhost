package app.simplecloud.serverhost.runtime.launcher

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

class ServerHostPropertiesBootstrapTest {

    @TempDir
    lateinit var directory: Path

    private val path: Path by lazy { directory.resolve("serverhost.properties") }

    @Test
    fun `creates default serverhost properties when no env vars are set`() {
        ServerHostPropertiesBootstrap.ensureDefaultFile(
            path = path,
            envvarKeys = listOf("CONTROLLER_URL", "PORT_RANGE", "NETWORK_ID"),
            propertyDefaults = ::controllerAndPortDefaults,
            getenv = ::emptyEnvironment,
        )

        val content = path.readText()
        assertTrue(content.contains("CONTROLLER_URL=https://controller.simplecloud.app"))
        assertTrue(content.contains("PORT_RANGE=50000-60000"))
        assertFalse(content.contains("NETWORK_ID="))
    }

    @Test
    fun `does not create properties file when runtime env vars are set`() {
        ServerHostPropertiesBootstrap.ensureDefaultFile(
            path = path,
            envvarKeys = listOf("NETWORK_ID"),
            propertyDefaults = ::failIfComputed,
            getenv = ::environmentWithNetworkId,
        )

        assertFalse(path.exists())
    }

    @Test
    fun `does not overwrite existing properties file`() {
        path.writeText("NETWORK_ID=existing\n")

        ServerHostPropertiesBootstrap.ensureDefaultFile(
            path = path,
            envvarKeys = listOf("NETWORK_ID"),
            propertyDefaults = ::failIfComputed,
            getenv = ::emptyEnvironment,
        )

        assertEquals("NETWORK_ID=existing\n", path.readText())
    }

    private fun controllerAndPortDefaults(): Map<String, String> = mapOf(
        "CONTROLLER_URL" to "https://controller.simplecloud.app",
        "PORT_RANGE" to "50000-60000",
    )

    // The defaults are only computed for a new file, as computing them runs the terminal multiplexers.
    private fun failIfComputed(): Map<String, String> = fail("the defaults were computed although no file is written")

    private fun emptyEnvironment(name: String): String? = null

    private fun environmentWithNetworkId(name: String): String? = when (name) {
        "NETWORK_ID" -> "network-from-env"
        else -> null
    }
}
