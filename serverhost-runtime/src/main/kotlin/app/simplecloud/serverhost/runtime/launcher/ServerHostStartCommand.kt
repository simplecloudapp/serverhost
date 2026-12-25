package app.simplecloud.serverhost.runtime.launcher

import app.simplecloud.serverhost.runtime.ServerHostRuntime
import app.simplecloud.serverhost.runtime.ServerHostSettings
import app.simplecloud.serverhost.runtime.findUnsupportedPlatformReason
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexerFactory
import app.simplecloud.serverhost.runtime.update.ServerhostRestartSettings
import app.simplecloud.serverhost.shared.http.HttpPolicy
import com.github.ajalt.clikt.command.SuspendingCliktCommand
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.context
import com.github.ajalt.clikt.parameters.options.*
import com.github.ajalt.clikt.parameters.types.path
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ServerHostStartCommand : SuspendingCliktCommand() {

    val networkIdPath: Path by option(help = "Network ID file", envvar = "NETWORK_ID_FILE")
        .path()
        .defaultRequiringEnvvar(Path.of("./secrets/network-id.key"))

    val networkSecretPath: Path by option(help = "Network secret file", envvar = "NETWORK_SECRET_FILE")
        .path()
        .defaultRequiringEnvvar(Path.of("./secrets/network-secret.key"))

    val serverhostIdPath: Path by option(help = "Serverhost ID file", envvar = "SERVERHOST_ID_FILE")
        .path()
        .defaultRequiringEnvvar(Path.of("./secrets/serverhost-id.key"))

    val sharedPrivateKeyPath: Path by option(
        help = "Shared private key file used to decrypt network secrets",
        envvar = "SHARED_PRIVATE_KEY_FILE",
    )
        .path()
        .defaultRequiringEnvvar(Path.of("./secrets/shared-private.key"))

    val serverHostIp: String by option(help = "Server host IP address", envvar = "SERVER_HOST_IP")
        .defaultRequiringEnvvar(DEFAULT_SERVER_HOST_IP)

    val networkId: String by option(help = "Network ID", envvar = "NETWORK_ID")
        .defaultRequiringEnvvar("")

    val networkSecret: String by option(help = "Network secret", envvar = "NETWORK_SECRET")
        .defaultRequiringEnvvar("")

    val controllerUrl: String by option(help = "Controller base URL", envvar = "CONTROLLER_URL")
        .convert { value -> parseControllerUrl(value) }
        .defaultRequiringEnvvar("https://controller.simplecloud.app")

    val natsUrl: String by option(help = "NATS URL", envvar = "NATS_URL")
        .defaultRequiringEnvvar("wss://nats.simplecloud.app:443")

    val natsFailoverReconnectAfter: Duration by option(
        help = "Force a full NATS reconnect after this reconnecting duration (e.g. 30s, 2m, 1h; 0s keeps a " +
            "disconnected connection; a closed one is still replaced)",
        envvar = "NATS_FAILOVER_RECONNECT_AFTER",
    )
        .convert { value -> parseDuration("NATS_FAILOVER_RECONNECT_AFTER", value) }
        .defaultRequiringEnvvar(30.seconds)

    val cachePath: Path by option(help = "Cache path", envvar = "CACHE_PATH")
        .path()
        .defaultRequiringEnvvar(Path.of("cache"))

    val trustedHttpHosts: Set<String> by option(
        help = "Comma-separated hosts, such as an internal mirror, that server, plugin and configurator downloads " +
            "and workflow uploads may reach over plain HTTP and on private addresses. All other hosts must use " +
            "HTTPS and public addresses.",
        envvar = "TRUSTED_HTTP_HOSTS",
    )
        .convert { HttpPolicy.parseTrustedHosts(it) }
        .defaultRequiringEnvvar(emptySet())

    val portRange: IntRange by option(help = "Port range (format: start-end)", envvar = "PORT_RANGE")
        .convert { value -> parsePortRange("PORT_RANGE", value, DEFAULT_PORT_RANGE) }
        .defaultRequiringEnvvar(DEFAULT_PORT_RANGE)

    val deploymentType: DeploymentType by option(help = "Deployment type", envvar = "DEPLOYMENT_TYPE")
        .convert { value -> DeploymentType.valueOf(value.uppercase()) }
        .defaultRequiringEnvvar(DEFAULT_DEPLOYMENT_TYPE)

    val multiplexer: String? by option(
        help = "Terminal multiplexer to use (screen or tmux). Defaults to the first available one.",
        envvar = "MULTIPLEXER",
    )

    val updaterCommand: String by option(
        help = "Command used to trigger self-update and restart",
        envvar = "UPDATER_COMMAND",
    )
        .defaultRequiringEnvvar(ServerhostRestartSettings.DEFAULT_UPDATE_COMMAND)

    val restartCommand: String by option(
        help = "Command used to restart without updating when the controller requests it",
        envvar = "RESTART_COMMAND",
    )
        .defaultRequiringEnvvar(ServerhostRestartSettings.DEFAULT_RESTART_COMMAND)

    val updaterStartupGracePeriod: Duration by option(
        help = "How long to wait before assuming the update or restart command started (e.g. 5s, 30s, 1m; " +
            "0s assumes it right away)",
        envvar = "UPDATER_STARTUP_GRACE_PERIOD",
    )
        .convert { value -> parseDuration("UPDATER_STARTUP_GRACE_PERIOD", value) }
        .defaultRequiringEnvvar(10.seconds)

    val updaterMaxDuration: Duration by option(
        help = "Maximum runtime of the update or restart command before it is treated as stuck (e.g. 1m, 2m, 5m)",
        envvar = "UPDATER_MAX_DURATION",
    )
        .convert { value -> parseMaxCommandDuration("UPDATER_MAX_DURATION", value, DEFAULT_UPDATER_MAX_DURATION) }
        .defaultRequiringEnvvar(DEFAULT_UPDATER_MAX_DURATION)

    val fileBrowserHost: String by option(help = "File browser REST API bind host", envvar = "FILE_BROWSER_HOST")
        .defaultRequiringEnvvar(DEFAULT_FILE_BROWSER_HOST)

    val fileBrowserPort: Int by option(
        help = "File browser REST API port. Set to 0 to disable.",
        envvar = "FILE_BROWSER_PORT",
    )
        .convert { value -> parsePort("FILE_BROWSER_PORT", value) }
        .defaultRequiringEnvvar(DEFAULT_FILE_BROWSER_PORT)

    val fileBrowserRoots: List<Path> by option(
        help = "Comma-separated file browser root directories. Must include the serverhost working directory. " +
            "Defaults to the serverhost working directory.",
        envvar = "FILE_BROWSER_ROOTS",
    )
        .convert { value -> parseFileBrowserRoots("FILE_BROWSER_ROOTS", value) }
        .defaultRequiringEnvvar(listOf(Path.of(".")))

    val serverhostGatewayUrl: String by option(
        help = "Serverhost gateway base URL. Leave empty to disable the outbound gateway tunnel.",
        envvar = "SERVERHOST_GATEWAY_URL",
    )
        .defaultRequiringEnvvar("https://serverhosts.simplecloud.app")

    /**
     * This command, reading options missing from the command line and the environment from the properties file at
     * [path]. The file is created with [buildPropertyDefaults] if neither it nor any of the environment variables
     * exist.
     */
    fun withPropertiesFile(
        path: Path = Path.of(ServerHostPropertiesBootstrap.FILE_NAME),
        getenv: (String) -> String? = System::getenv,
    ): ServerHostStartCommand = context {
        valueSource = ServerHostPropertiesBootstrap.valueSource(path, ::findPropertyDefaults, getenv)
    }

    // Looking up the first available multiplexer runs the multiplexers, so it happens only when a new file is written.
    private fun findPropertyDefaults(): Map<String, String> {
        val defaultMultiplexer = TerminalMultiplexerFactory.getDefault()
        return buildPropertyDefaults(defaultMultiplexer?.name)
    }

    /**
     * The defaults written to a new `serverhost.properties`, by environment variable. [defaultMultiplexer] is the
     * first available multiplexer; without one, the file names none.
     */
    internal fun buildPropertyDefaults(defaultMultiplexer: String?): Map<String, String> = buildMap {
        put("SERVER_HOST_IP", DEFAULT_SERVER_HOST_IP)
        put("DEPLOYMENT_TYPE", DEFAULT_DEPLOYMENT_TYPE.toString())
        if (defaultMultiplexer != null) put("MULTIPLEXER", defaultMultiplexer)
        put("FILE_BROWSER_HOST", DEFAULT_FILE_BROWSER_HOST)
        put("FILE_BROWSER_PORT", DEFAULT_FILE_BROWSER_PORT.toString())
    }

    // Fails with the reason, and exit code 1, on a platform the serverhost doesn't run on. Also exits with code 1 when
    // the serverhost has nothing to run with, after the runtime logged why.
    override suspend fun run() {
        val unsupportedPlatformReason = findUnsupportedPlatformReason(Platform.detectCurrent())
        if (unsupportedPlatformReason != null) {
            throw CliktError(unsupportedPlatformReason)
        }
        ServerHostRuntime(settings()).start()
        // start() returns only when the serverhost has no network credentials or ID to run with.
        throw ProgramResult(1)
    }

    internal fun settings(): ServerHostSettings = ServerHostSettings(
        networkIdPath = networkIdPath,
        networkSecretPath = networkSecretPath,
        serverhostIdPath = serverhostIdPath,
        sharedPrivateKeyPath = sharedPrivateKeyPath,
        serverHostIp = serverHostIp,
        networkId = networkId,
        networkSecret = networkSecret,
        controllerUrl = controllerUrl,
        natsUrl = natsUrl,
        natsFailoverReconnectAfter = natsFailoverReconnectAfter,
        cachePath = cachePath,
        trustedHttpHosts = trustedHttpHosts,
        portRange = portRange,
        deploymentType = deploymentType,
        multiplexer = multiplexer,
        restart = ServerhostRestartSettings(
            updateCommand = updaterCommand,
            restartCommand = restartCommand,
            startupGracePeriod = updaterStartupGracePeriod,
            maxDuration = updaterMaxDuration,
        ),
        fileBrowserHost = fileBrowserHost,
        fileBrowserPort = fileBrowserPort,
        fileBrowserRoots = fileBrowserRoots,
        serverhostGatewayUrl = serverhostGatewayUrl,
    )

    /**
     * Sets [value] as the default. The option must have an envvar, as `serverhost.properties` is read by envvar name.
     */
    private fun <EachT : Any, ValueT> NullableOption<EachT, ValueT>.defaultRequiringEnvvar(
        value: EachT,
    ): OptionWithValues<EachT, EachT, ValueT> {
        requireNotNull(envvar) {
            "Options with a default must have an envvar, so that serverhost.properties can set them"
        }
        return default(value)
    }

    private companion object {
        const val DEFAULT_SERVER_HOST_IP = "0.0.0.0"
        const val DEFAULT_FILE_BROWSER_HOST = "127.0.0.1"
        const val DEFAULT_FILE_BROWSER_PORT = 18080
        val DEFAULT_DEPLOYMENT_TYPE = DeploymentType.LOCAL
        val DEFAULT_PORT_RANGE = 50000..60000
        val DEFAULT_UPDATER_MAX_DURATION = 5.minutes
    }
}
