package app.simplecloud.serverhost.runtime.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CliContextsTest {

    @TempDir
    lateinit var home: Path

    @Test
    fun `reads the installation directory of each context`() {
        val config = """
            {
              "currentContext": "other",
              "contexts": {
                "other": { "installationDir": "/srv/other" },
                "Production EU": { "installationDir": "/srv/lobby" }
              }
            }
        """.trimIndent()

        assertEquals(
            mapOf("other" to "/srv/other", "Production EU" to "/srv/lobby"),
            CliContexts.readInstallationDirectories(parseConfig(config)),
        )
    }

    @Test
    fun `ignores contexts without an installation and blank names`() {
        val config = """
            {
              "contexts": {
                "cloud-only": { "orgId": "x" },
                "": { "installationDir": "/srv/host" }
              }
            }
        """.trimIndent()

        assertEquals(emptyMap(), CliContexts.readInstallationDirectories(parseConfig(config)))
    }

    @Test
    fun `reads the CLI config from the home directory and compares real paths`() {
        val installation = Files.createDirectories(home.resolve("install"))
        val link = Files.createSymbolicLink(home.resolve("install-link"), installation)
        writeConfig("""{ "contexts": { "local-test": { "installationDir": "$link" } } }""")

        assertEquals("local-test", CliContexts.findContextOf(installation, home.toString()))
    }

    @Test
    fun `prefers the active context when several have the installation`() {
        val installation = Files.createDirectories(home.resolve("install"))
        writeConfig(
            """
            {
              "currentContext": "b",
              "contexts": {
                "a": { "installationDir": "$installation" },
                "b": { "installationDir": "$installation" }
              }
            }
            """.trimIndent(),
        )

        assertEquals("b", CliContexts.findContextOf(installation, home.toString()))
    }

    @Test
    fun `finds no context without a readable config`() {
        val installation = Files.createDirectories(home.resolve("install"))

        assertNull(CliContexts.findContextOf(installation, home.toString()))
        writeConfig("not json")
        assertNull(CliContexts.findContextOf(installation, home.toString()))
        assertNull(CliContexts.findContextOf(installation, home = null))
    }

    @Test
    fun `the CLI gets the context of this installation, or none to run in its active context`() {
        assertEquals(
            listOf("'--context=local-test'"),
            CliContexts.buildContextArguments("local-test"),
        )
        assertEquals(emptyList(), CliContexts.buildContextArguments(null))
    }

    @Test
    fun `sh receives any context name as one argument`() {
        val name = "Production EU's \$HOME `x`"
        val argument = CliContexts.quoteContextArgument(name)
        val process = ProcessBuilder("sh", "-c", "printf '%s' $argument").start()

        assertEquals("--context=$name", process.inputStream.bufferedReader().readText())
    }

    private fun parseConfig(config: String): JsonObject {
        val element = Json.parseToJsonElement(config)
        return element.jsonObject
    }

    private fun writeConfig(config: String) {
        val directory = Files.createDirectories(home.resolve(".config/simplecloud"))
        Files.writeString(directory.resolve("config.json"), config)
    }
}
