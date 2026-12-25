package app.simplecloud.serverhost.runtime.process.terminal

import app.simplecloud.serverhost.runtime.process.LaunchFailure
import app.simplecloud.serverhost.runtime.process.LaunchSpec
import app.simplecloud.serverhost.runtime.process.MemoryLimits
import app.simplecloud.serverhost.runtime.process.Program
import app.simplecloud.serverhost.runtime.process.Runtime
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TerminalHostTest {

    private val tempDir = Files.createTempDirectory("TerminalHostTest")
    private val directory = Files.createTempDirectory(tempDir, "terminal-host")

    // Stands in for the process the session runs; the program under test exits on its own.
    private val sessionProcess = ProcessBuilder("sleep", "30").start()
    private val multiplexer = FakeTerminalMultiplexer(pid = sessionProcess.pid())

    // A JDK whose `java` prints its arguments, found through a link like /usr/bin/java.
    private val jdk = Files.createTempDirectory(tempDir, "jdk")
    private val javaLink = Files.createTempDirectory(tempDir, "links").resolve("java")
    private val findJava = { version: String ->
        when (version) {
            "21" -> javaLink.toString()
            else -> null
        }
    }

    @AfterTest
    fun stopSessionProcess() {
        sessionProcess.destroyForcibly()
        tempDir.toFile().deleteRecursively()
    }

    @Test
    fun `executable arguments reach the program unchanged`() {
        val arguments = listOf("a b", "", "\"quoted\"", "\$HOME", "x;y", "it's", "back\\slash", "*", "\$(id)")
        val program = Program(listOf(printArguments().toString()) + arguments)

        host().start(LaunchSpec("Lobby-7", program, directory))

        assertEquals(arguments, awaitPrintedArguments())
        assertTrue(multiplexer.killedSessions.isEmpty())
    }

    @Test
    fun `the command runs in the working directory`() {
        printArguments()

        host().start(LaunchSpec("Lobby-7", Program(listOf("./print-arguments", "nogui")), directory))

        assertEquals(listOf("nogui"), awaitPrintedArguments())
    }

    @Test
    fun `java of the requested version comes first on the session's PATH`() {
        val realJdk = installFakeJdk()
        val program = Program(listOf("java", "-Xmx128M", "-jar", "server.jar"), Runtime.Java("21"))

        host().start(LaunchSpec("Lobby-7", program, directory, mapOf("SERVER_PORT" to "25565")))

        assertEquals(listOf("-Xmx128M", "-jar", "server.jar"), awaitPrintedArguments())
        assertEquals(
            mapOf(
                "SERVER_PORT" to "25565",
                "PATH" to "$realJdk/bin:/usr/bin:/bin",
                "JAVA_HOME" to realJdk.toString(),
            ),
            multiplexer.startedSessions.single().environment,
        )
    }

    @Test
    fun `a missing java fails before a session starts`() {
        val program = Program(listOf("java", "-jar", "server.jar"), Runtime.Java("17"))

        val failure = assertFailsWith<LaunchFailure> { host().start(LaunchSpec("Lobby-7", program, directory)) }

        assertEquals(LaunchFailure.FAILED_TO_START, failure.reason)
        assertTrue(multiplexer.startedSessions.isEmpty())
    }

    @Test
    fun `memory limits are not applied`() {
        val spec = LaunchSpec(
            "Lobby-7",
            Program(listOf(printArguments().toString(), "started")),
            directory,
            memoryLimits = MemoryLimits(limitMegabytes = 1638, reservationMegabytes = 716),
        )

        host().start(spec)

        assertEquals(listOf("started"), awaitPrintedArguments())
        assertEquals(emptyMap(), multiplexer.startedSessions.single().environment)
    }

    // Servers run their start wrapper through `/bin/sh -c`, so `$VARIABLES` in that payload still expand.
    @Test
    fun `a shell program still expands its own payload`() {
        val program = Program(
            listOf("/bin/sh", "-c", "exec ${printArguments()} --port \"\$SERVER_PORT\" 'single quoted'"),
        )

        host().start(LaunchSpec("Lobby-7", program, directory, mapOf("SERVER_PORT" to "25565")))

        assertEquals(listOf("--port", "25565", "single quoted"), awaitPrintedArguments())
    }

    @Test
    fun `the session replaces its shell with the program`() {
        val recording = FakeTerminalMultiplexer(pid = sessionProcess.pid(), runsCommands = false)

        TerminalHost(recording, findJava).start(LaunchSpec("Lobby-7", Program(listOf("/srv/a b", "it's")), directory))

        assertEquals("exec '/srv/a b' 'it'\\''s'", recording.startedSessions.single().command)
    }

    @Test
    fun `kills the session when its process can't be found`() {
        val missingProcess = FakeTerminalMultiplexer(pid = null)
        val program = Program(listOf(printArguments().toString()))

        val failure = assertFailsWith<LaunchFailure> {
            TerminalHost(missingProcess, findJava).start(LaunchSpec("Lobby-7", program, directory))
        }

        assertEquals(LaunchFailure.FAILED_TO_START, failure.reason)
        assertEquals(listOf("Lobby-7"), missingProcess.killedSessions)
    }

    // The session may be another server's, which must keep running.
    @Test
    fun `an existing session of that name fails the start without being killed`() {
        val occupied = FakeTerminalMultiplexer(pid = sessionProcess.pid(), existingSessions = setOf("Lobby-7"))
        val program = Program(listOf(printArguments().toString()))

        val failure = assertFailsWith<LaunchFailure> {
            TerminalHost(occupied, findJava).start(LaunchSpec("Lobby-7", program, directory))
        }

        assertEquals(LaunchFailure.FAILED_TO_START, failure.reason)
        assertEquals("A fake session named Lobby-7 already exists", failure.message)
        assertTrue(occupied.startedSessions.isEmpty())
        assertTrue(occupied.killedSessions.isEmpty())
    }

    // A session of that name may exist and belong to another server, so the start doesn't go on.
    @Test
    fun `a session check that fails fails the start and says why`() {
        val undecided = FakeTerminalMultiplexer(pid = sessionProcess.pid(), sessionCheckFails = true)
        val program = Program(listOf(printArguments().toString()))

        val failure = assertFailsWith<LaunchFailure> {
            TerminalHost(undecided, findJava).start(LaunchSpec("Lobby-7", program, directory))
        }

        assertEquals(LaunchFailure.FAILED_TO_START, failure.reason)
        val expected = "Failed to check for an existing fake session Lobby-7: fake -ls did not finish within 5s"
        assertEquals(expected, failure.message)
        assertTrue(undecided.startedSessions.isEmpty())
    }

    // tmux gives up on a session start after a timeout, but the session may exist and run the server anyway.
    @Test
    fun `kills a new session when starting it fails`() {
        val timingOut = FakeTerminalMultiplexer(pid = sessionProcess.pid(), startFails = true)
        val program = Program(listOf(printArguments().toString()))

        val failure = assertFailsWith<LaunchFailure> {
            TerminalHost(timingOut, findJava).start(LaunchSpec("Lobby-7", program, directory))
        }

        assertEquals(LaunchFailure.FAILED_TO_START, failure.reason)
        assertEquals(listOf("Lobby-7"), timingOut.killedSessions)
    }

    @Test
    fun `a failed session kill keeps the start failure`() {
        val unkillable = FakeTerminalMultiplexer(pid = null, killFails = true)
        val program = Program(listOf(printArguments().toString()))

        val failure = assertFailsWith<LaunchFailure> {
            TerminalHost(unkillable, findJava).start(LaunchSpec("Lobby-7", program, directory))
        }

        assertEquals(LaunchFailure.FAILED_TO_START, failure.reason)
        assertEquals("kill failed", failure.suppressed.single().message)
    }

    private fun host() = TerminalHost(multiplexer, findJava, serverhostPath = "/usr/bin:/bin")

    // Returns the JDK's real location, which the link hides.
    private fun installFakeJdk(): Path {
        val java = Files.createDirectories(jdk.resolve("bin")).resolve("java")
        writePrintArguments(java)
        Files.createSymbolicLink(javaLink, java)
        return jdk.toRealPath()
    }

    private fun printArguments(): Path = writePrintArguments(directory.resolve("print-arguments"))

    // Writes one argument per line, then renames the file so it is complete once it exists.
    private fun writePrintArguments(script: Path): Path {
        Files.writeString(
            script,
            "#!/bin/sh\nprintf '%s\\n' \"\$@\" > arguments.tmp && mv arguments.tmp arguments.txt\n",
        )
        script.toFile().setExecutable(true)
        return script
    }

    private fun awaitPrintedArguments(): List<String> {
        val output = directory.resolve("arguments.txt")
        val deadline = System.currentTimeMillis() + 5_000
        while (!output.exists() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        return Files.readAllLines(output)
    }
}
