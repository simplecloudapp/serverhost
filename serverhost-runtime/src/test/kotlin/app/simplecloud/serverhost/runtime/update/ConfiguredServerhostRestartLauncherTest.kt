package app.simplecloud.serverhost.runtime.update

import app.simplecloud.serverhost.runtime.process.inheritedEnvironment
import app.simplecloud.serverhost.runtime.process.terminal.FakeTerminalMultiplexer
import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexer
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ConfiguredServerhostRestartLauncherTest {

    // The launcher's HOME, so that no test reads the CLI config of the machine it runs on.
    @TempDir
    lateinit var home: Path

    @Test
    fun `the default update command gets the version pin and then the CLI context`() {
        val arguments = ConfiguredServerhostRestartLauncher.buildUpdateArguments(
            ServerhostRestartSettings.DEFAULT_UPDATE_COMMAND,
            "0.0.1-beta.94",
            "local-test",
        )

        assertEquals(listOf("--set", "serverhost=0.0.1-beta.94", "'--context=local-test'"), arguments)
    }

    @Test
    fun `the default update command is not pinned to a blank or unsafe version, with a warning for each`() {
        val defaultCommand = ServerhostRestartSettings.DEFAULT_UPDATE_COMMAND
        val warnings = startRecordingWarnings(ConfiguredServerhostRestartLauncher::class.java)
        val (blankVersion, unsafeVersion) = warnings.use {
            val blank = ConfiguredServerhostRestartLauncher.buildUpdateArguments(defaultCommand, "", null)
            val unsafe = ConfiguredServerhostRestartLauncher.buildUpdateArguments(
                defaultCommand,
                "1.2.3; rm -rf /",
                "local-test",
            )
            blank to unsafe
        }

        assertEquals(emptyList(), blankVersion)
        assertEquals(listOf("'--context=local-test'"), unsafeVersion)
        val expectedWarnings = listOf(
            "The controller sent no update version; updating without a version pin",
            "The update version '1.2.3; rm -rf /' contains unsafe characters; updating without a version pin",
        )
        assertEquals(expectedWarnings, warnings.messages.toList())
    }

    // A properties file may set either setting to either default; the version pin only makes sense for an update.
    @Test
    fun `every default command gets the CLI context in either setting and the version pin only as update command`() {
        val restartDefaultAsUpdate = ConfiguredServerhostRestartLauncher.buildUpdateArguments(
            ServerhostRestartSettings.DEFAULT_RESTART_COMMAND,
            "1.2.3",
            "local-test",
        )
        val updateDefaultAsRestart = ConfiguredServerhostRestartLauncher.contextArgumentsForDefault(
            ServerhostRestartSettings.DEFAULT_UPDATE_COMMAND,
            "local-test",
        )
        val earlierUpdateDefaultAsRestart = ConfiguredServerhostRestartLauncher.contextArgumentsForDefault(
            "sc restart --update --no-stop-servers",
            "local-test",
        )

        assertEquals(listOf("'--context=local-test'"), restartDefaultAsUpdate)
        assertEquals(listOf("'--context=local-test'"), updateDefaultAsRestart)
        assertEquals(listOf("'--context=local-test'"), earlierUpdateDefaultAsRestart)
    }

    @Test
    fun `the default commands start the CLI as simplecloud`() {
        assertEquals("simplecloud restart --update --no-stop-servers", ServerhostRestartSettings.DEFAULT_UPDATE_COMMAND)
        assertEquals(
            "simplecloud restart serverhost --no-update --no-stop-servers",
            ServerhostRestartSettings.DEFAULT_RESTART_COMMAND,
        )
    }

    @Test
    fun `the earlier sc defaults still get the version pin and the CLI context`() {
        val updateArguments = ConfiguredServerhostRestartLauncher.buildUpdateArguments(
            "sc restart --update --no-stop-servers",
            "1.2.3",
            "local-test",
        )
        val restartArguments = ConfiguredServerhostRestartLauncher.contextArgumentsForDefault(
            "sc restart serverhost --no-update --no-stop-servers",
            "local-test",
        )

        assertEquals(listOf("--set", "serverhost=1.2.3", "'--context=local-test'"), updateArguments)
        assertEquals(listOf("'--context=local-test'"), restartArguments)
    }

    @Test
    fun `other commands get no arguments added`() {
        val updateArguments =
            ConfiguredServerhostRestartLauncher.buildUpdateArguments("sc restart --update", "1.2.3", "local-test")
        val restartArguments =
            ConfiguredServerhostRestartLauncher.contextArgumentsForDefault("sc restart serverhost", "local-test")

        assertEquals(emptyList(), updateArguments)
        assertEquals(emptyList(), restartArguments)
    }

    @Test
    fun `a custom update command runs as configured, without a version pin or CLI context`() {
        val multiplexer = FakeTerminalMultiplexer(pid = null, runsCommands = false)
        val launcher = createLauncher(multiplexer, updateCommand = " ./update.sh --now ")

        launcher.startUpdateCommand("1.2.3")

        assertEquals("./update.sh --now", multiplexer.startedSessions.single().command)
    }

    @Test
    fun `a custom restart command runs as configured, without a CLI context`() {
        val multiplexer = FakeTerminalMultiplexer(pid = null, runsCommands = false)
        val launcher = createLauncher(multiplexer, restartCommand = "./restart.sh")

        launcher.startRestartCommand()

        assertEquals("./restart.sh", multiplexer.startedSessions.single().command)
    }

    // Without --context, the CLI would restart the installation of its active context instead of this one.
    @Test
    fun `a default command gets the context of this installation from the CLI config, a custom one doesn't`() {
        writeCliConfigAndExecutable()
        val defaultMultiplexer = FakeTerminalMultiplexer(pid = null, runsCommands = false)
        val customMultiplexer = FakeTerminalMultiplexer(pid = null, runsCommands = false)

        createLauncher(defaultMultiplexer).startRestartCommand()
        createLauncher(customMultiplexer, restartCommand = "./restart.sh").startRestartCommand()

        val defaultCommand = defaultMultiplexer.startedSessions.single().command
        assertTrue(defaultCommand.endsWith(" restart serverhost --no-update --no-stop-servers '--context=this-host'"))
        assertEquals("./restart.sh", customMultiplexer.startedSessions.single().command)
    }

    @Test
    fun `the session of the command gets the PATH with the directories the CLI is commonly installed to`() {
        val multiplexer = FakeTerminalMultiplexer(pid = null, runsCommands = false)
        val launcher = createLauncher(multiplexer, restartCommand = "./restart.sh")

        val command = launcher.startRestartCommand()

        val session = multiplexer.startedSessions.single()
        val sessionPath = session.environment.getValue("PATH").split(File.pathSeparator)
        assertIs<SessionRestartCommand>(command)
        assertTrue(session.name.startsWith("sc-restart-"))
        assertTrue("/usr/local/bin" in sessionPath)
        assertTrue("/snap/bin" in sessionPath)
    }

    @Test
    fun `without a multiplexer the command runs as a child process`() {
        val launcher = createLauncher(multiplexer = null, restartCommand = "exit 0")

        val command = launcher.startRestartCommand()

        assertIs<ProcessRestartCommand>(command)
    }

    @Test
    fun `a command that fails within the startup grace period fails the start`() {
        val launcher = createLauncher(multiplexer = null, restartCommand = "exit 1")

        val error = assertFailsWith<IllegalStateException> { launcher.startRestartCommand() }

        assertTrue(error.message.orEmpty().startsWith("The command failed with exit code 1"))
    }

    @Test
    fun `a session that fails to start is killed, and only that one`() {
        val existingSession = "sc-restart-1"
        val multiplexer =
            FakeTerminalMultiplexer(pid = null, startFails = true, existingSessions = setOf(existingSession))
        val clock = Clock.fixed(Instant.ofEpochMilli(START_MILLIS), ZoneOffset.UTC)
        val launcher = createLauncher(multiplexer, restartCommand = "./restart.sh", clock = clock)

        assertFailsWith<IOException> { launcher.startRestartCommand() }

        assertEquals(listOf("sc-restart-$START_MILLIS"), multiplexer.killedSessions)
    }

    @Test
    fun `a session whose start fails in another way than with an IOException is killed too`() {
        val multiplexer = FailingStartMultiplexer()
        val clock = Clock.fixed(Instant.ofEpochMilli(START_MILLIS), ZoneOffset.UTC)
        val launcher = createLauncher(multiplexer, restartCommand = "./restart.sh", clock = clock)

        assertFailsWith<IllegalStateException> { launcher.startRestartCommand() }

        assertEquals(listOf("sc-restart-$START_MILLIS"), multiplexer.killedSessions)
    }

    // The serverhost's own PATH may lack the folder the CLI was installed to, such as ~/.bun/bin.
    @Test
    fun `the CLI is looked up on the PATH with the common install folders added`() {
        val cli = home.resolve(".bun/bin/simplecloud")
        cli.parent.createDirectories()
        cli.writeText("#!/bin/sh\n")
        cli.toFile().setExecutable(true)
        val multiplexer = FakeTerminalMultiplexer(pid = null, runsCommands = false)
        val environment = mapOf("HOME" to home.toString(), "PATH" to home.resolve("empty").toString())
        val launcher = createLauncher(multiplexer, environment = environment)

        launcher.startRestartCommand()

        val command = multiplexer.startedSessions.single().command
        assertTrue(command.startsWith("'$cli' restart serverhost"), command)
    }

    @Test
    fun `update session names contain the version with every character tmux would rename replaced, and the time`() {
        val withVersion =
            ConfiguredServerhostRestartLauncher.buildUpdateSessionName("V0.0.1-beta.98+Build/7:x", START_MILLIS)
        val withoutVersion = ConfiguredServerhostRestartLauncher.buildUpdateSessionName("", START_MILLIS)

        assertEquals("sc-updater-v0-0-1-beta-98-build-7-x-$START_MILLIS", withVersion)
        assertEquals("sc-updater-unknown-$START_MILLIS", withoutVersion)
    }

    @Test
    fun `restart session names carry the time and no version`() {
        val sessionName = ConfiguredServerhostRestartLauncher.buildRestartSessionName(START_MILLIS)

        assertEquals("sc-restart-$START_MILLIS", sessionName)
    }

    private fun createLauncher(
        multiplexer: TerminalMultiplexer?,
        updateCommand: String = ServerhostRestartSettings.DEFAULT_UPDATE_COMMAND,
        restartCommand: String = ServerhostRestartSettings.DEFAULT_RESTART_COMMAND,
        clock: Clock = Clock.systemUTC(),
        environment: Map<String, String> = inheritedEnvironment() + ("HOME" to home.toString()),
    ): ConfiguredServerhostRestartLauncher {
        val settings = ServerhostRestartSettings(
            updateCommand = updateCommand,
            restartCommand = restartCommand,
            startupGracePeriod = 10.seconds,
            maxDuration = 5.minutes,
        )
        return ConfiguredServerhostRestartLauncher(settings, multiplexer, clock, environment)
    }

    // A CLI in the launcher's ~/.bun/bin, and a CLI config in which this installation has the context `this-host` and
    // another one is active.
    private fun writeCliConfigAndExecutable() {
        val executable = home.resolve(".bun/bin").createDirectories().resolve("simplecloud")
        executable.writeText("#!/bin/sh\n")
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"))
        val installation = System.getProperty("user.dir")
        val config = """
            {
              "currentContext": "other",
              "contexts": {
                "other": { "installationDir": "/srv/other" },
                "this-host": { "installationDir": "$installation" }
              }
            }
        """.trimIndent()
        home.resolve(".config/simplecloud").createDirectories().resolve("config.json").writeText(config)
    }

    /** Fails every session start with an IllegalStateException and records the sessions it kills. */
    private class FailingStartMultiplexer : TerminalMultiplexer {
        val killedSessions = CopyOnWriteArrayList<String>()

        override val name = "failing"

        override fun isAvailable() = true

        override fun startDetached(
            sessionName: String,
            command: String,
            workingDir: File,
            environment: Map<String, String>,
        ) = error("the session $sessionName could not be started")

        override fun buildAttachCommand(sessionName: String) = "failing attach $sessionName"

        override fun sessionExists(sessionName: String) = false

        override fun findProcessPid(sessionName: String): Long? = null

        override fun killSession(sessionName: String): Boolean = killedSessions.add(sessionName)
    }

    private companion object {
        const val START_MILLIS = 1_700_000_000_000L
    }
}
