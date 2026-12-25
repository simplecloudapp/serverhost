package app.simplecloud.serverhost.runtime

import app.simplecloud.controller.web.apis.ServersApi
import app.simplecloud.serverhost.configurator.ConfiguratorExecutor
import app.simplecloud.serverhost.configurator.RemoteConfiguratorCache
import app.simplecloud.serverhost.runtime.action.ApplySecretsAction
import app.simplecloud.serverhost.runtime.action.ConfiguratorAction
import app.simplecloud.serverhost.runtime.action.PluginsLoadAction
import app.simplecloud.serverhost.runtime.keepalive.ServerhostKeepAliveCoordinator
import app.simplecloud.serverhost.runtime.launcher.AppVersion
import app.simplecloud.serverhost.runtime.launcher.ResourceExtractor
import app.simplecloud.serverhost.runtime.minecraft.PlatformMapper
import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import app.simplecloud.serverhost.runtime.minecraft.plugins.CachedPluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.hangar.HangarPluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.modrinth.ModrinthPluginSource
import app.simplecloud.serverhost.runtime.minecraft.plugins.pluginApiHttpClient
import app.simplecloud.serverhost.runtime.minecraft.plugins.spigot.SpigetPluginSource
import app.simplecloud.serverhost.runtime.nats.NatsErrorListener
import app.simplecloud.serverhost.runtime.nats.NatsFailoverConnectionManager
import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.NetworkCredentials
import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.network.createControllerHttpClient
import app.simplecloud.serverhost.runtime.network.loadNetworkCredentials
import app.simplecloud.serverhost.runtime.network.loadServerhostIdentity
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.docker.DockerHost
import app.simplecloud.serverhost.runtime.process.java.JavaInstallationCache
import app.simplecloud.serverhost.runtime.process.java.JavaVersionDetector
import app.simplecloud.serverhost.runtime.process.terminal.TerminalHost
import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexer
import app.simplecloud.serverhost.runtime.process.terminal.TerminalMultiplexerFactory
import app.simplecloud.serverhost.runtime.receiver.ControllerRequestReceivers
import app.simplecloud.serverhost.runtime.receiver.ManualWorkflowExecutor
import app.simplecloud.serverhost.runtime.rest.FileBrowserWithTunnel
import app.simplecloud.serverhost.runtime.secrets.NetworkSecrets
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyPeerSync
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeploymentContext
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.server.deployment.ServerDirectories
import app.simplecloud.serverhost.runtime.server.deployment.ServerEvents
import app.simplecloud.serverhost.runtime.server.deployment.ServerFileDownloader
import app.simplecloud.serverhost.runtime.server.deployment.ServerLaunchSpecBuilder
import app.simplecloud.serverhost.runtime.server.deployment.ServerLaunchTools
import app.simplecloud.serverhost.runtime.server.deployment.port.PortFinder
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPorts
import app.simplecloud.serverhost.runtime.server.deployment.wrapper.ServerStartWrapper
import app.simplecloud.serverhost.runtime.sync.OrphanedServerStopper
import app.simplecloud.serverhost.runtime.update.ConfiguredServerhostRestartLauncher
import app.simplecloud.serverhost.runtime.update.ServerhostRestartCoordinator
import app.simplecloud.serverhost.shared.http.Downloader
import app.simplecloud.serverhost.shared.http.GuardedHttpClient
import app.simplecloud.serverhost.shared.http.HttpPolicy
import app.simplecloud.serverhost.workflows.ContextSectionSource
import app.simplecloud.serverhost.workflows.Workflows
import app.simplecloud.serverhost.workflows.action.defaults.CopyAction
import app.simplecloud.serverhost.workflows.action.defaults.DeleteAction
import app.simplecloud.serverhost.workflows.action.defaults.ForEachAction
import app.simplecloud.serverhost.workflows.action.defaults.UploadAction
import app.simplecloud.serverhost.workflows.action.defaults.archive.CompressAction
import app.simplecloud.serverhost.workflows.action.defaults.archive.DecompressAction
import app.simplecloud.serverhost.workflows.repository.WorkflowRepository
import io.nats.client.Connection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import org.apache.logging.log4j.LogManager
import java.nio.file.Paths
import java.time.Clock

/**
 * Runs the serverhost until it is cancelled: loads who it is, connects to the controller and NATS, takes over the
 * servers that survived the last run and serves the controller's requests.
 */
class ServerHostRuntime(
    private val settings: ServerHostSettings,
) {

    private val logger = LogManager.getLogger(ServerHostRuntime::class.java)
    private val startedAt = System.currentTimeMillis()
    private val cachePath = settings.cachePath.toAbsolutePath().normalize()
    private val serverDirectories = ServerDirectories(
        cachePath = cachePath,
        templatesDirectory = Paths.get("templates"),
        runningDirectory = Paths.get("running"),
    )
    private val httpClient = GuardedHttpClient(HttpPolicy(trustedHosts = settings.trustedHttpHosts))
    private val downloader = Downloader(httpClient)

    // Shared by the workflows and the deployments, so that one loader keeps a server file from being downloaded twice
    // at the same time.
    private val serverVersionLoader = ServerVersionLoader(downloader)
    private val platformMapper = PlatformMapper()

    /**
     * Starts the serverhost and suspends until the calling coroutine is cancelled, then stops it. Returns only if the
     * serverhost has no network credentials or ID to run with, after logging why.
     */
    suspend fun start() {
        val runtimeScope = CoroutineScope(currentCoroutineContext())
        logger.info("Starting ServerHostRuntime with version: ${AppVersion.CURRENT}")
        extractDefaultFiles()
        val controllerUrl = settings.controllerUrl
        val credentials = loadNetworkCredentials(
            controllerUrl = controllerUrl,
            networkIdPath = settings.networkIdPath,
            networkSecretPath = settings.networkSecretPath,
            explicitNetworkId = settings.networkId,
            explicitNetworkSecret = settings.networkSecret,
        ) ?: return
        val identity = loadServerhostIdentity(controllerUrl, credentials, settings.serverhostIdPath) ?: return
        val networkSecrets = NetworkSecrets.synchronize(controllerUrl, identity, settings.sharedPrivateKeyPath)
        networkSecrets.ensureVelocitySecret()

        val natsManager = startNatsConnection(identity.credentials)
        val multiplexer = findTerminalMultiplexer()
        val restartCoordinator = createServerhostRestartCoordinator(multiplexer)
        // Filled before servers are recovered or started; each keep-alive refreshes it.
        val javaInstallations = JavaInstallationCache(JavaVersionDetector::detectAllJavaVersions)
        javaInstallations.refresh()
        val keepAliveCoordinator = startKeepAlive(identity, natsManager, javaInstallations, restartCoordinator)
        val sharedKeyPeerSync = networkSecrets.startPeerSync(natsManager, runtimeScope)

        val secretFileAccessCoordinator = SecretFileAccessCoordinator()
        val workflowRepository = WorkflowRepository(Paths.get("workflows"), runtimeScope)
        val workflows = createWorkflows(workflowRepository, networkSecrets, secretFileAccessCoordinator)
        workflows.loadAndWatchWorkflows()
        val deployments = createDeployments(identity, workflows, natsManager, javaInstallations, multiplexer)
        deployments.recoverAll()

        startFileBrowserWithTunnel(identity, deployments, secretFileAccessCoordinator)
        val orphanedServerStopper = startOrphanedServerStopper(identity, deployments, natsManager)
        val manualWorkflowExecutor = ManualWorkflowExecutor(workflows::executeWorkflow)
        val receivers = ControllerRequestReceivers(
            identity,
            natsManager,
            deployments,
            manualWorkflowExecutor,
            cachePath,
            restartCoordinator::requestRestart,
        )
        natsManager.addConnectionCallback { connection ->
            registerNatsSubscriptions(connection, receivers, sharedKeyPeerSync)
        }

        logger.info("ServerHostRuntime started; waiting for shutdown")
        try {
            awaitCancellation()
        } finally {
            logger.info("Stopping ServerHostRuntime")
            orphanedServerStopper.stop()
            receivers.stop()
            sharedKeyPeerSync.stop()
            keepAliveCoordinator.stop()
            restartCoordinator.stop()
            natsManager.shutdown()
            workflows.close()
            workflowRepository.close()
        }
    }

    private fun extractDefaultFiles() {
        ResourceExtractor.extractResourceDirectoryIfMissing("structure/workflows", Paths.get("workflows"))
        ResourceExtractor.extractResourceDirectoryIfMissing("structure/options", Paths.get("options"))
    }

    private fun startNatsConnection(credentials: NetworkCredentials): NatsFailoverConnectionManager {
        logger.info("NATS failover full reconnect timeout: ${settings.natsFailoverReconnectAfter}")
        val natsManager = NatsFailoverConnectionManager(
            natsUrl = settings.natsUrl,
            networkId = credentials.networkId,
            networkSecret = credentials.networkSecret,
            errorListener = NatsErrorListener(),
            failoverReconnectAfter = settings.natsFailoverReconnectAfter,
        )
        natsManager.start()
        return natsManager
    }

    // Looked up once, as looking up runs the multiplexers; servers and update and restart commands run in it.
    private fun findTerminalMultiplexer(): TerminalMultiplexer? {
        val multiplexer = TerminalMultiplexerFactory.getByNameOrDefault(settings.multiplexer)
        when (multiplexer) {
            null -> logger.warn(
                "No terminal multiplexer (screen or tmux) is available: local servers can't start, and update and " +
                    "restart commands run without one",
            )

            else -> logger.info("Using terminal multiplexer: ${multiplexer.name}")
        }
        return multiplexer
    }

    private fun createServerhostRestartCoordinator(multiplexer: TerminalMultiplexer?): ServerhostRestartCoordinator {
        val clock = Clock.systemUTC()
        val launcher = ConfiguredServerhostRestartLauncher(settings.restart, multiplexer, clock)
        val coordinator = ServerhostRestartCoordinator(
            currentVersion = AppVersion.CURRENT,
            launcher = launcher,
            clock = clock,
        )
        if (!coordinator.updatesEnabled) {
            logger.warn("The version of this build is unknown, so automatic updates are off; restarts still work.")
        }
        return coordinator
    }

    private fun startKeepAlive(
        identity: ServerhostIdentity,
        natsSender: NatsSender,
        javaInstallations: JavaInstallationCache,
        restartCoordinator: ServerhostRestartCoordinator,
    ): ServerhostKeepAliveCoordinator {
        val keepAliveCoordinator = ServerhostKeepAliveCoordinator(
            natsSender = natsSender,
            identity = identity,
            startedAt = startedAt,
            javaInstallations = javaInstallations,
            onResponse = restartCoordinator::onKeepAliveResponse,
        )
        keepAliveCoordinator.start()
        return keepAliveCoordinator
    }

    private fun createWorkflows(
        workflowRepository: WorkflowRepository,
        networkSecrets: NetworkSecrets,
        secretFileAccessCoordinator: SecretFileAccessCoordinator,
    ): Workflows {
        val pluginApiClient = pluginApiHttpClient()
        val configuratorExecutor = ConfiguratorExecutor(
            RemoteConfiguratorCache(downloader, cachePath.resolve("configurators")),
            downloader,
            Paths.get("options", "configurators"),
        )
        val actions = listOf(
            CopyAction(),
            DeleteAction(),
            ConfiguratorAction(cachePath, serverVersionLoader, configuratorExecutor),
            ApplySecretsAction(secretFileAccessCoordinator),
            PluginsLoadAction(
                downloader = downloader,
                modrinth = CachedPluginSource(ModrinthPluginSource(pluginApiClient, platformMapper)),
                hangar = CachedPluginSource(HangarPluginSource(pluginApiClient, platformMapper)),
                spigot = CachedPluginSource(SpigetPluginSource(pluginApiClient)),
            ),
            ForEachAction(),
            CompressAction(),
            DecompressAction(),
            UploadAction(httpClient),
        )
        val networkContextSections = mapOf(
            "secrets" to ContextSectionSource(networkSecrets.secretsProvider::contextNode),
            "env" to ContextSectionSource(networkSecrets.environmentVariablesProvider::contextNode),
        )
        return Workflows(workflowRepository, actions, networkContextSections)
    }

    private fun createDeployments(
        identity: ServerhostIdentity,
        workflows: Workflows,
        natsSender: NatsSender,
        javaInstallations: JavaInstallationCache,
        multiplexer: TerminalMultiplexer?,
    ): ServerDeployments {
        val findJavaExecutable = { version: String ->
            javaInstallations.findFirstJavaOrRediscover(version)?.executablePath
        }
        // Recovered servers keep the host they were started on, so both hosts exist.
        val hosts = mapOf(
            DeploymentType.LOCAL to TerminalHost(multiplexer, findJavaExecutable),
            DeploymentType.DOCKER to DockerHost(),
        )
        logger.info("Using deployment type: ${settings.deploymentType}")

        val startWrapper = ServerStartWrapper(
            cachePath = cachePath,
            networkId = identity.networkId,
            natsUrl = settings.natsUrl,
            serverHostId = identity.serverhostId,
            serverHostIp = settings.serverHostIp,
        )
        val launchTools = ServerLaunchTools(
            fileDownloader = ServerFileDownloader(serverVersionLoader),
            startWrapper = startWrapper,
            launchSpecBuilder = ServerLaunchSpecBuilder(
                networkCredentials = identity.credentials,
                natsUrl = settings.natsUrl,
                controllerUrl = settings.controllerUrl,
                startWrapper = startWrapper,
            ),
        )
        val deploymentContext = ServerDeploymentContext(
            directories = serverDirectories,
            workflows = workflows,
            platformMapper = platformMapper,
            launchTools = launchTools,
            events = ServerEvents(natsSender, identity.networkId, settings.serverHostIp),
            ports = ServerPorts(defaultRange = settings.portRange, finder = PortFinder()),
        )
        return ServerDeployments(deploymentContext, settings.deploymentType, hosts)
    }

    private fun startFileBrowserWithTunnel(
        identity: ServerhostIdentity,
        deployments: ServerDeployments,
        secretFileAccessCoordinator: SecretFileAccessCoordinator,
    ) {
        val fileBrowserWithTunnel = FileBrowserWithTunnel(
            host = settings.fileBrowserHost,
            port = settings.fileBrowserPort,
            roots = settings.fileBrowserRoots,
            cachePath = cachePath,
            controllerUrl = settings.controllerUrl,
            gatewayUrl = settings.serverhostGatewayUrl,
        )
        fileBrowserWithTunnel.start(identity, deployments, serverDirectories, secretFileAccessCoordinator)
    }

    private fun startOrphanedServerStopper(
        identity: ServerhostIdentity,
        deployments: ServerDeployments,
        natsManager: NatsFailoverConnectionManager,
    ): OrphanedServerStopper {
        val controllerClient = createControllerHttpClient(identity.credentials)
        val orphanedServerStopper = OrphanedServerStopper(
            serversApi = ServersApi(basePath = settings.controllerUrl, client = controllerClient),
            networkId = identity.networkId,
            serverhostId = identity.serverhostId,
            deployments = deployments,
        )
        natsManager.addConnectedCallback(orphanedServerStopper::checkWhileNatsConnected)
        return orphanedServerStopper
    }

    // Subscriptions belong to a connection's dispatcher, so every new connection needs them again.
    private fun registerNatsSubscriptions(
        connection: Connection,
        receivers: ControllerRequestReceivers,
        sharedKeyPeerSync: SharedKeyPeerSync,
    ) {
        val dispatcher = connection.createDispatcher()
        receivers.subscribe(dispatcher)
        sharedKeyPeerSync.onConnectionRefresh(dispatcher)
    }
}
