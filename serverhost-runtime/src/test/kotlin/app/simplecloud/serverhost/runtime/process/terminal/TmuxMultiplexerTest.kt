package app.simplecloud.serverhost.runtime.process.terminal

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TmuxMultiplexerTest {

    private val multiplexer = TmuxMultiplexer()

    @Test
    fun `session environment values are passed literally before the shell command`() {
        val workingDir = File("server directory").absoluteFile
        val value = "spaces 'quotes' \"double quotes\" \$dollar ; =value\nnewline"
        val environment = mapOf("SIMPLECLOUD_PROPERTY" to value, "SIMPLECLOUD_EMPTY" to "")

        val builder = multiplexer.buildDetachedCommand("lobby-1", "exec ./start-wrapper", workingDir, environment)

        assertEquals(
            listOf(
                "tmux", "new-session", "-d", "-s", "lobby-1", "-c", workingDir.absolutePath,
                "-e", "SIMPLECLOUD_PROPERTY=$value", "-e", "SIMPLECLOUD_EMPTY=",
                "sh", "-c", "exec ./start-wrapper",
            ),
            builder.command(),
        )
        assertEquals(workingDir, builder.directory())
    }

    @Test
    fun `each session receives its own server environment`() {
        val first = multiplexer.buildDetachedCommand(
            "lobby-1",
            "server",
            File("."),
            mapOf("SIMPLECLOUD_PORT" to "25565"),
        )
        val second = multiplexer.buildDetachedCommand(
            "lobby-2",
            "server",
            File("."),
            mapOf("SIMPLECLOUD_PORT" to "25566"),
        )

        assertEquals("SIMPLECLOUD_PORT=25565", first.command()[8])
        assertEquals("SIMPLECLOUD_PORT=25566", second.command()[8])
    }

    @Test
    fun `commands without an explicit environment still work`() {
        val builder = multiplexer.buildDetachedCommand("updater", "update", File("."))

        assertFalse(builder.command().contains("-e"))
        assertEquals(listOf("sh", "-c", "update"), builder.command().takeLast(3))
    }

    @Test
    fun `trailing semicolons preserve property values and the shell command`() {
        val builder = multiplexer.buildDetachedCommand(
            "lobby-1",
            "exec server;",
            File("."),
            mapOf("SIMPLECLOUD_MESSAGE" to "hello;", "SIMPLECLOUD_ESCAPED" to "hello\\;"),
        )

        assertEquals("SIMPLECLOUD_MESSAGE=hello\\;", builder.command()[8])
        assertEquals("SIMPLECLOUD_ESCAPED=hello\\\\;", builder.command()[10])
        assertEquals("exec server\\;", builder.command().last())
        assertEquals("hello;", builder.environment()["SIMPLECLOUD_MESSAGE"])
        assertEquals("hello\\;", builder.environment()["SIMPLECLOUD_ESCAPED"])
    }

    @Test
    fun `session environment requires tmux 3_2 or newer`() {
        listOf("tmux 3.2", "tmux 3.2a", "tmux 3.4", "tmux 3.10", "tmux 4.0", "tmux 3.5-next").forEach {
            assertTrue(multiplexer.supportsSessionEnvironment(it), it)
        }
        listOf("tmux 2.9a", "tmux 3.0", "tmux 3.1c", "tmux unknown", "", "3.2").forEach {
            assertFalse(multiplexer.supportsSessionEnvironment(it), it)
        }
    }
}
