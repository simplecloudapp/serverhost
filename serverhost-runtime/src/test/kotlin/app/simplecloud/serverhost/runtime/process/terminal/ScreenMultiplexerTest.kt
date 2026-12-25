package app.simplecloud.serverhost.runtime.process.terminal

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenMultiplexerTest {

    @TempDir
    lateinit var sessionDirectory: Path

    private val multiplexer = ScreenMultiplexer()

    @Test
    fun `detached command receives the server environment`() {
        val builder = multiplexer.buildDetachedCommand(
            "lobby-1",
            "server",
            File("."),
            mapOf("SIMPLECLOUD_PORT" to "25565"),
        )

        assertEquals("25565", builder.environment()["SIMPLECLOUD_PORT"])
        assertEquals(listOf("screen", "-dmS", "lobby-1", "sh", "-c", "server"), builder.command())
    }

    @Test
    fun `extractSessionPidFromScreenList returns pid for exact session`() {
        val screenListOutput = """
            There are screens on:
            \t61813.lobby-1\t(Detached)
            \t61814.proxy-1\t(Detached)
            2 Sockets in /run/screens/S-user.
        """.trimIndent().replace("\\t", "\t")

        val pid = ScreenMultiplexer.extractSessionPidFromScreenList(screenListOutput, "lobby-1")

        assertEquals(61813L, pid)
    }

    @Test
    fun `extractSessionPidFromScreenList returns null for unmatched session`() {
        val screenListOutput = """
            There are screens on:
            \t61813.lobby-12\t(Detached)
            \t61814.proxy-1\t(Detached)
            2 Sockets in /run/screens/S-user.
        """.trimIndent().replace("\\t", "\t")

        val pid = ScreenMultiplexer.extractSessionPidFromScreenList(screenListOutput, "lobby-1")

        assertNull(pid)
    }

    @Test
    fun `extractPidFromPgrepOutput uses first non-empty line deterministically`() {
        val pgrepOutput = "\n  85349\n85388\n"

        val pid = ScreenMultiplexer.extractPidFromPgrepOutput(pgrepOutput)

        assertEquals(85349L, pid)
    }

    @Test
    fun `pgrep fallback matches the exact session name`() {
        val pattern = Regex(ScreenMultiplexer.buildPgrepPattern("Lobby-1.x"))

        assertTrue(pattern.containsMatchIn("SCREEN -dmS Lobby-1.x sh -c exec '/bin/sh' '-c' 'exec wrapper'"))
        assertFalse(pattern.containsMatchIn("SCREEN -dmS Lobby-1.x2 sh -c exec '/bin/sh'"))
        assertFalse(pattern.containsMatchIn("SCREEN -dmS Lobby-1ax sh -c exec '/bin/sh'"))
    }

    @Test
    fun `kill session only quits the exact session on a real screen`() {
        val screen = ScreenMultiplexer()
        assumeTrue(screen.isAvailable(), "screen not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val longer = "${name}2"
        val directory = sessionDirectory.toFile()
        screen.startDetached(longer, "exec sleep 60", directory, emptyMap())

        try {
            assertFalse(screen.killSession(name))
            assertTrue(awaitProcessPid(screen, longer) != null)
            assertTrue(screen.killSession(longer))
        } finally {
            screen.killSession(longer)
        }
    }

    @Test
    fun `startDetached returns once the session exists on a real screen`() {
        val screen = ScreenMultiplexer()
        assumeTrue(screen.isAvailable(), "screen not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val directory = sessionDirectory.toFile()

        try {
            screen.startDetached(name, "exec sleep 60", directory, emptyMap())

            assertTrue(screen.sessionExists(name))
        } finally {
            screen.killSession(name)
        }
    }

    // A SCREENDIR that isn't a directory makes `screen -dmS` exit with 1 without creating the session.
    @Test
    fun `startDetached fails when screen can't create the session on a real screen`() {
        val screen = ScreenMultiplexer()
        assumeTrue(screen.isAvailable(), "screen not installed")
        val name = "simplecloud-test-${System.nanoTime()}"
        val directory = sessionDirectory
        val notADirectory = Files.createFile(directory.resolve("not-a-directory"))
        val environment = mapOf("SCREENDIR" to notADirectory.toString())

        val error = assertFailsWith<IOException> {
            screen.startDetached(name, "exec sleep 60", directory.toFile(), environment)
        }

        assertEquals("screen failed to create the session $name (exit code 1)", error.message)
        assertFalse(screen.sessionExists(name))
    }

    // The window starts its program shortly after the session exists.
    private fun awaitProcessPid(screen: ScreenMultiplexer, sessionName: String): Long? {
        val deadline = System.currentTimeMillis() + 5_000
        while (screen.findProcessPid(sessionName) == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }
        return screen.findProcessPid(sessionName)
    }
}
