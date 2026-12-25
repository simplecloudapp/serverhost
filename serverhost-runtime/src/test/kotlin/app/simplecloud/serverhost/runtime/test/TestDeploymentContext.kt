package app.simplecloud.serverhost.runtime.test

import app.simplecloud.serverhost.runtime.minecraft.PlatformMapper
import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.NetworkCredentials
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeploymentContext
import app.simplecloud.serverhost.runtime.server.deployment.ServerDirectories
import app.simplecloud.serverhost.runtime.server.deployment.ServerEvents
import app.simplecloud.serverhost.runtime.server.deployment.ServerFileDownloader
import app.simplecloud.serverhost.runtime.server.deployment.ServerLaunchSpecBuilder
import app.simplecloud.serverhost.runtime.server.deployment.ServerLaunchTools
import app.simplecloud.serverhost.runtime.server.deployment.port.PortFinder
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPorts
import app.simplecloud.serverhost.runtime.server.deployment.wrapper.ServerStartWrapper
import app.simplecloud.serverhost.workflows.Workflows
import java.nio.file.Path

const val TEST_NATS_URL = "nats://127.0.0.1:4222"
const val TEST_SERVER_HOST_IP = "10.0.0.5"

/**
 * A start wrapper with fixed network settings.
 */
fun testStartWrapper(
    cachePath: Path,
    credentials: NetworkCredentials = TEST_NETWORK_CREDENTIALS,
): ServerStartWrapper = ServerStartWrapper(
    cachePath = cachePath,
    networkId = credentials.networkId,
    natsUrl = TEST_NATS_URL,
    serverHostId = "serverhost-1",
    serverHostIp = TEST_SERVER_HOST_IP,
)

/**
 * A launch spec builder with fixed network settings, running servers under [startWrapper].
 */
fun testLaunchSpecBuilder(
    cachePath: Path,
    credentials: NetworkCredentials = TEST_NETWORK_CREDENTIALS,
    startWrapper: ServerStartWrapper = testStartWrapper(cachePath, credentials),
): ServerLaunchSpecBuilder = ServerLaunchSpecBuilder(
    networkCredentials = credentials,
    natsUrl = TEST_NATS_URL,
    controllerUrl = "http://controller:8080",
    startWrapper = startWrapper,
)

/**
 * A deployment context in [cachePath] (templates and server directories inside it) that publishes its events on
 * [natsSender] and hands out ports from [portFinder].
 */
fun testDeploymentContext(
    cachePath: Path,
    natsSender: NatsSender = NoopNatsSender(),
    credentials: NetworkCredentials = TEST_NETWORK_CREDENTIALS,
    workflows: Workflows = testWorkflows(),
    portFinder: PortFinder = PortFinder(),
): ServerDeploymentContext {
    val startWrapper = testStartWrapper(cachePath, credentials)
    val launchTools = ServerLaunchTools(
        fileDownloader = ServerFileDownloader(ServerVersionLoader(testDownloader())),
        startWrapper = startWrapper,
        launchSpecBuilder = testLaunchSpecBuilder(cachePath, credentials, startWrapper),
    )
    return ServerDeploymentContext(
        directories = testServerDirectories(cachePath),
        workflows = workflows,
        platformMapper = PlatformMapper(),
        launchTools = launchTools,
        events = ServerEvents(natsSender, credentials.networkId, TEST_SERVER_HOST_IP),
        ports = ServerPorts(50_000..60_000, portFinder),
    )
}

/**
 * Server directories in [cachePath]: templates and server directories inside it.
 */
fun testServerDirectories(cachePath: Path): ServerDirectories =
    ServerDirectories(cachePath, cachePath.resolve("templates"), cachePath.resolve("running"))

/**
 * Whether the start wrapper binaries were built (they need Go); every server start extracts one.
 */
fun startWrapperBuilt(): Boolean =
    ServerStartWrapper::class.java.getResource("/start-wrapper/start-wrapper-all.zip") != null
