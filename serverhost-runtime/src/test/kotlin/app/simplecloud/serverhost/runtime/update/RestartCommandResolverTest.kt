package app.simplecloud.serverhost.runtime.update

import app.simplecloud.serverhost.runtime.test.startRecordingInfo
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RestartCommandResolverTest {

    @TempDir
    lateinit var directory: Path

    private val bin: Path by lazy { directory.resolve("bin").createDirectories() }
    private val emptyBin: Path by lazy { directory.resolve("empty").createDirectories() }

    @Test
    fun `other commands stay as they are`() {
        val command = RestartCommandResolver.resolveCommand("./update.sh --now", environment(bin))

        assertEquals("./update.sh --now", command)
    }

    @Test
    fun `sc resolves to the quoted executable on the PATH and keeps its arguments`() {
        val sc = executable(bin, "sc")

        val withArguments = RestartCommandResolver.resolveCommand(
            "sc  restart --update --no-stop-servers",
            environment(emptyBin, bin),
        )
        val withoutArguments = RestartCommandResolver.resolveCommand("sc", environment(bin))

        assertEquals("'$sc' restart --update --no-stop-servers", withArguments)
        assertEquals("'$sc'", withoutArguments)
    }

    @Test
    fun `simplecloud resolves to simplecloud even when sc is installed too`() {
        executable(bin, "sc")
        val simplecloud = executable(bin, "simplecloud")

        val (command, infoMessages) = startRecordingInfo(RestartCommandResolver::class.java).use { recorded ->
            val resolved = RestartCommandResolver.resolveCommand("simplecloud restart", environment(bin))
            resolved to recorded.messages.toList()
        }

        assertEquals("'$simplecloud' restart", command)
        assertEquals(listOf("Found 'simplecloud' at '$simplecloud'"), infoMessages)
    }

    @Test
    fun `sh runs the quoted executable of a path with single quotes`() {
        val quotedBin = directory.resolve("it's").resolve("bin").createDirectories()
        val sc = Files.createFile(quotedBin.resolve("sc"))
        Files.writeString(sc, "#!/bin/sh\nprintf '%s' \"$0\"\n")
        sc.toFile().setExecutable(true)

        val command = RestartCommandResolver.resolveCommand("sc", environment(quotedBin))
        val process = ProcessBuilder("sh", "-c", command).start()

        assertEquals(sc.toString(), process.inputStream.bufferedReader().readText())
    }

    @Test
    fun `a missing sc fails`() {
        val error = assertFailsWith<IllegalStateException> {
            RestartCommandResolver.resolveCommand("sc restart", environment(emptyBin))
        }

        assertEquals("Could not find 'sc' of the command 'sc restart' on the PATH", error.message)
    }

    @Test
    fun `files that are not executable are skipped`() {
        Files.createFile(bin.resolve("sc"))

        assertFailsWith<IllegalStateException> {
            RestartCommandResolver.resolveCommand("sc restart", environment(bin))
        }
    }

    @Test
    fun `only an upper-case PATH is searched, as environment names are case-sensitive`() {
        executable(bin, "sc")
        val lowerCasePath = mapOf("Path" to bin.toString())

        assertFailsWith<IllegalStateException> {
            RestartCommandResolver.resolveCommand("sc restart", lowerCasePath)
        }
    }

    private fun environment(vararg path: Path): Map<String, String> =
        mapOf("PATH" to path.joinToString(File.pathSeparator))

    private fun executable(directory: Path, name: String): Path {
        val file = Files.createFile(directory.resolve(name))
        file.toFile().setExecutable(true)
        return file
    }
}
