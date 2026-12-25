package app.simplecloud.serverhost.runtime.launcher

import app.simplecloud.serverhost.runtime.ServerHostSettings
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexerFactory
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import app.simplecloud.serverhost.runtime.update.ServerhostRestartSettings
import com.github.ajalt.clikt.core.BadParameterValue
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.parsers.CommandLineParser
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ServerHostStartCommandTest {

    @TempDir
    lateinit var directory: Path

    private val propertiesFile: Path by lazy { directory.resolve("serverhost.properties") }

    @Test
    fun `uses the defaults and writes the property defaults to a new properties file`() {
        val command = parse(emptyList(), emptyMap())
        val defaultMultiplexer = TerminalMultiplexerFactory.getDefault()
        val multiplexerLine = when (defaultMultiplexer) {
            null -> ""
            else -> "MULTIPLEXER=${defaultMultiplexer.name}\n"
        }

        assertEquals(Path.of("./secrets/network-id.key"), command.networkIdPath)
        assertEquals(Path.of("./secrets/network-secret.key"), command.networkSecretPath)
        assertEquals(Path.of("./secrets/serverhost-id.key"), command.serverhostIdPath)
        assertEquals(Path.of("./secrets/shared-private.key"), command.sharedPrivateKeyPath)
        assertEquals("0.0.0.0", command.serverHostIp)
        assertEquals("", command.networkId)
        assertEquals("", command.networkSecret)
        assertEquals("https://controller.simplecloud.app", command.controllerUrl)
        assertEquals("wss://nats.simplecloud.app:443", command.natsUrl)
        assertEquals(30.seconds, command.natsFailoverReconnectAfter)
        assertEquals(Path.of("cache"), command.cachePath)
        assertEquals(50000..60000, command.portRange)
        assertEquals(DeploymentType.LOCAL, command.deploymentType)
        assertEquals(defaultMultiplexer?.name, command.multiplexer)
        assertEquals("simplecloud restart --update --no-stop-servers", command.updaterCommand)
        assertEquals("simplecloud restart serverhost --no-update --no-stop-servers", command.restartCommand)
        assertEquals(10.seconds, command.updaterStartupGracePeriod)
        assertEquals(5.minutes, command.updaterMaxDuration)
        assertEquals("127.0.0.1", command.fileBrowserHost)
        assertEquals(18080, command.fileBrowserPort)
        assertEquals(listOf(Path.of(".")), command.fileBrowserRoots)
        assertEquals("https://serverhosts.simplecloud.app", command.serverhostGatewayUrl)

        assertEquals(
            "# SimpleCloud ServerHost configuration\n" +
                "# Environment variables with the same names override these values.\n" +
                "\n" +
                "SERVER_HOST_IP=0.0.0.0\n" +
                "DEPLOYMENT_TYPE=LOCAL\n" +
                multiplexerLine +
                "FILE_BROWSER_HOST=127.0.0.1\n" +
                "FILE_BROWSER_PORT=18080\n",
            propertiesFile.readText(),
        )
    }

    @Test
    fun `without a configured multiplexer the option is unset`() {
        Files.writeString(propertiesFile, "SERVER_HOST_IP=1.1.1.1\n")

        val command = parse(emptyList(), emptyMap())

        assertNull(command.multiplexer)
    }

    @Test
    fun `a new properties file names a multiplexer only when one is available`() {
        val command = ServerHostStartCommand()

        val withoutMultiplexer = command.buildPropertyDefaults(defaultMultiplexer = null)
        val withMultiplexer = command.buildPropertyDefaults(defaultMultiplexer = "tmux")

        assertFalse("MULTIPLEXER" in withoutMultiplexer)
        assertEquals("tmux", withMultiplexer["MULTIPLEXER"])
    }

    @Test
    fun `the command line wins over the environment, which wins over the properties file`() {
        Files.writeString(
            propertiesFile,
            "SERVER_HOST_IP=1.1.1.1\nNATS_URL=nats://file\nCONTROLLER_URL=http://file\nPORT_RANGE=1-2\n",
        )

        val command = parse(
            listOf("--controller-url", "http://cli"),
            mapOf("NATS_URL" to "nats://env", "CONTROLLER_URL" to "http://env"),
        )

        assertEquals("http://cli", command.controllerUrl)
        assertEquals("nats://env", command.natsUrl)
        assertEquals("1.1.1.1", command.serverHostIp)
        assertEquals(1..2, command.portRange)
        assertEquals("127.0.0.1", command.fileBrowserHost)
    }

    @Test
    fun `the restart command is read from RESTART_COMMAND`() {
        val command = parse(emptyList(), mapOf("RESTART_COMMAND" to "./restart.sh"))

        assertEquals("./restart.sh", command.restartCommand)
    }

    // So the network credentials' errors name serverhost.properties too.
    @Test
    fun `the network ID and secret can come from the properties file`() {
        Files.writeString(propertiesFile, "NETWORK_ID=file-network\nNETWORK_SECRET=file-secret\n")

        val command = parse(emptyList(), emptyMap())

        assertEquals("file-network", command.networkId)
        assertEquals("file-secret", command.networkSecret)
    }

    @Test
    fun `no properties file is written when the environment configures the serverhost`() {
        val command = parse(emptyList(), mapOf("NETWORK_ID" to "network"))

        assertEquals("network", command.networkId)
        assertFalse(propertiesFile.exists())
    }

    @Test
    fun `maps every option to its own settings field`() {
        val command = parse(
            listOf(
                "--network-id-path", "network-id-path",
                "--network-secret-path", "network-secret-path",
                "--serverhost-id-path", "serverhost-id-path",
                "--shared-private-key-path", "shared-private-key-path",
                "--server-host-ip", "10.0.0.1",
                "--network-id", "network-id",
                "--network-secret", "network-secret",
                "--controller-url", "http://controller",
                "--nats-url", "nats://nats",
                "--nats-failover-reconnect-after", "11s",
                "--cache-path", "cache-path",
                "--trusted-http-hosts", " mirror.internal, ,10.0.0.3",
                "--port-range", "100-200",
                "--deployment-type", "docker",
                "--multiplexer", "tmux",
                "--updater-command", "update-command",
                "--restart-command", "restart-command",
                "--updater-startup-grace-period", "12s",
                "--updater-max-duration", "13m",
                "--file-browser-host", "10.0.0.2",
                "--file-browser-port", "18081",
                "--file-browser-roots", "root-a,root-b",
                "--serverhost-gateway-url", "http://gateway",
            ),
            emptyMap(),
        )

        assertEquals(
            ServerHostSettings(
                networkIdPath = Path.of("network-id-path"),
                networkSecretPath = Path.of("network-secret-path"),
                serverhostIdPath = Path.of("serverhost-id-path"),
                sharedPrivateKeyPath = Path.of("shared-private-key-path"),
                serverHostIp = "10.0.0.1",
                networkId = "network-id",
                networkSecret = "network-secret",
                controllerUrl = "http://controller",
                natsUrl = "nats://nats",
                natsFailoverReconnectAfter = 11.seconds,
                cachePath = Path.of("cache-path"),
                trustedHttpHosts = setOf("mirror.internal", "10.0.0.3"),
                portRange = 100..200,
                deploymentType = DeploymentType.DOCKER,
                multiplexer = "tmux",
                restart = ServerhostRestartSettings(
                    updateCommand = "update-command",
                    restartCommand = "restart-command",
                    startupGracePeriod = 12.seconds,
                    maxDuration = 13.minutes,
                ),
                fileBrowserHost = "10.0.0.2",
                fileBrowserPort = 18081,
                fileBrowserRoots = listOf(Path.of("root-a"), Path.of("root-b")),
                serverhostGatewayUrl = "http://gateway",
            ),
            command.settings(),
        )
    }

    // A URL that can't be parsed never starts to work, so it stops the startup instead of being retried.
    @Test
    fun `the controller URL must be an HTTP or HTTPS URL`() {
        val unreachableHost = parse(listOf("--controller-url", "https://controller.invalid"), emptyMap())
        assertEquals("https://controller.invalid", unreachableHost.controllerUrl)

        assertRejected(
            listOf("--controller-url", "controller.simplecloud.app"),
            "CONTROLLER_URL is not a valid URL: 'controller.simplecloud.app'",
        )
        assertRejected(
            listOf("--controller-url", "ftp://controller.simplecloud.app"),
            "CONTROLLER_URL is not a valid URL: ",
        )
    }

    @Test
    fun `a controller URL from the properties file that isn't a URL is named in the error`() {
        Files.writeString(propertiesFile, "CONTROLLER_URL=controller.simplecloud.app\n")

        val error = assertFailsWith<BadParameterValue> { parse(emptyList(), emptyMap()) }

        assertContains(error.message.orEmpty(), "CONTROLLER_URL is not a valid URL: 'controller.simplecloud.app'")
    }

    // serverhost.properties uses the envvar names, so the message names the option by its envvar, next to the flag
    // that Clikt adds.
    @Test
    fun `an invalid value from the properties file is named in the error`() {
        val invalidValues = mapOf(
            "PORT_RANGE=a-2" to "PORT_RANGE: 'a' is not a port number",
            "FILE_BROWSER_PORT=70000" to "FILE_BROWSER_PORT: port 70000 is not between 0 and 65535",
            "UPDATER_STARTUP_GRACE_PERIOD=10" to "UPDATER_STARTUP_GRACE_PERIOD: invalid duration '10'",
            "FILE_BROWSER_ROOTS= , " to "FILE_BROWSER_ROOTS needs at least one file browser root",
        )
        for ((property, expectedMessage) in invalidValues) {
            Files.writeString(propertiesFile, "$property\n")

            val error = assertFailsWith<BadParameterValue> { parse(emptyList(), emptyMap()) }

            assertContains(error.message.orEmpty(), expectedMessage)
        }
    }

    @Test
    fun `a port range must be two port numbers, the start not after the end`() {
        assertEquals(0..65535, parse(listOf("--port-range", "0-65535"), emptyMap()).portRange)

        assertRejected(listOf("--port-range", "50000"), "PORT_RANGE must be in format 'start-end'")
        assertRejected(listOf("--port-range", "1-2-3"), "PORT_RANGE must be in format 'start-end'")
        assertRejected(listOf("--port-range", "a-2"), "PORT_RANGE: 'a' is not a port number")
        assertRejected(
            listOf("--port-range", "2-1"),
            "PORT_RANGE: the start port must be less than or equal to the end port",
        )
    }

    // Older releases accepted such a range, and a serverhost updates itself, so it must still start.
    @Test
    fun `a port range above 65535 from an older configuration is replaced by the default with a warning`() {
        Files.writeString(propertiesFile, "PORT_RANGE=50000-65536\n")

        val warnings = startRecordingWarnings(ServerHostStartCommand::class.java)
        val command = warnings.use { parse(emptyList(), emptyMap()) }

        assertEquals(50000..60000, command.portRange)
        assertEquals(
            listOf("Ignoring PORT_RANGE=50000-65536: ports go from 0 to 65535. Using the default 50000-60000 instead."),
            warnings.messages,
        )
    }

    @Test
    fun `the file browser port is a port number`() {
        assertEquals(0, parse(listOf("--file-browser-port", "0"), emptyMap()).fileBrowserPort)

        assertRejected(listOf("--file-browser-port", "http"), "FILE_BROWSER_PORT: 'http' is not a port number")
        assertRejected(
            listOf("--file-browser-port", "65536"),
            "FILE_BROWSER_PORT: port 65536 is not between 0 and 65535",
        )
    }

    @Test
    fun `durations need a number and a unit`() {
        val command = parse(
            listOf("--updater-startup-grace-period", "500MS", "--updater-max-duration", " 2h "),
            emptyMap(),
        )

        assertEquals(500.milliseconds, command.updaterStartupGracePeriod)
        assertEquals(2.hours, command.updaterMaxDuration)

        assertRejected(
            listOf("--updater-startup-grace-period", "10"),
            "UPDATER_STARTUP_GRACE_PERIOD: invalid duration '10'",
        )
        assertRejected(
            listOf("--nats-failover-reconnect-after", "1d"),
            "NATS_FAILOVER_RECONNECT_AFTER: invalid duration '1d'",
        )
    }

    @Test
    fun `zero is a valid startup grace period and NATS reconnect timeout`() {
        val command = parse(
            listOf("--updater-startup-grace-period", "0s", "--nats-failover-reconnect-after", "0s"),
            emptyMap(),
        )

        assertEquals(Duration.ZERO, command.updaterStartupGracePeriod)
        assertEquals(Duration.ZERO, command.natsFailoverReconnectAfter)
    }

    // Older releases accepted zero, and a serverhost updates itself, so it must still start.
    @Test
    fun `a zero maximum command duration is replaced by the default with a warning`() {
        val warnings = startRecordingWarnings(ServerHostStartCommand::class.java)
        val command = warnings.use { parse(emptyList(), mapOf("UPDATER_MAX_DURATION" to "0s")) }

        assertEquals(5.minutes, command.updaterMaxDuration)
        assertEquals(
            listOf(
                "Ignoring UPDATER_MAX_DURATION=0s: the duration must be longer than zero. Using the default 5m instead.",
            ),
            warnings.messages,
        )
    }

    @Test
    fun `the file browser needs at least one root`() {
        val command = parse(listOf("--file-browser-roots", " a, ,b "), emptyMap())

        assertEquals(listOf(Path.of("a"), Path.of("b")), command.fileBrowserRoots)
        assertRejected(listOf("--file-browser-roots", " , "), "FILE_BROWSER_ROOTS needs at least one file browser root")
    }

    @Test
    fun `an unknown deployment type is rejected`() {
        assertEquals(DeploymentType.DOCKER, parse(listOf("--deployment-type", "Docker"), emptyMap()).deploymentType)

        assertFailsWith<BadParameterValue> { parse(listOf("--deployment-type", "kubernetes"), emptyMap()) }
    }

    // Also checks that Clikt names the option the message is about.
    private fun assertRejected(arguments: List<String>, expectedMessage: String) {
        val error = assertFailsWith<BadParameterValue> { parse(arguments, emptyMap()) }

        assertContains(error.message.orEmpty(), expectedMessage)
        assertEquals(arguments.first(), error.paramName)
    }

    private fun parse(arguments: List<String>, environment: Map<String, String>): ServerHostStartCommand {
        val command = ServerHostStartCommand()
            .withPropertiesFile(propertiesFile) { environment[it] }
            .context { envvarReader = { environment[it] } }
        CommandLineParser.parseAndRun(command, arguments) {}
        return command
    }
}
