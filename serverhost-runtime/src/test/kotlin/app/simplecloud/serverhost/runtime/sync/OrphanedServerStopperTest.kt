package app.simplecloud.serverhost.runtime.sync

import app.simplecloud.controller.web.apis.ServersApi
import app.simplecloud.serverhost.runtime.network.FakeControllerClient
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.server.deployment.DeploymentInformationCache
import app.simplecloud.serverhost.runtime.server.deployment.FakeProcessHost
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.server.deployment.port.PortFinder
import app.simplecloud.serverhost.runtime.test.RecordingNatsSender
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class OrphanedServerStopperTest {

    @TempDir
    lateinit var cacheRoot: Path

    private val portFinder = PortFinder()
    private val localHost = FakeProcessHost(DeploymentType.LOCAL)
    private val nats = RecordingNatsSender()
    private val scheduler = TestCoroutineScheduler()

    @Test
    fun `stops nothing when the controller's list can't be fetched`() {
        val listedServer = recoverRunningServer("listed-server", pid = 1)
        val stopper = stopper(FakeControllerClient(mapOf(SERVERS to listOf(500 to "{}"))), recoverAll())

        stopper.stopOrphanedServers()

        assertEquals(0, listedServer.stops.get())
    }

    @Test
    fun `logs a failed list with its status only, without the response body`() {
        val failure = 500 to """{"error":"database error near secret-detail"}"""
        val stopper = stopper(FakeControllerClient(mapOf(SERVERS to listOf(failure))), recoverAll())

        val (messages, exceptions) = startRecordingErrors(OrphanedServerStopper::class.java).use { recorded ->
            stopper.stopOrphanedServers()
            recorded.messages.toList() to recorded.exceptions.toList()
        }

        assertEquals(listOf("Failed to list this serverhost's servers at the controller: status 500"), messages)
        assertEquals(emptyList(), exceptions)
    }

    @Test
    fun `stops the servers the controller doesn't list and keeps the listed ones`() {
        val listedServer = recoverRunningServer("listed-server", pid = 1)
        val orphanedServer = recoverRunningServer("orphaned-server", pid = 2)
        val listedResponse = 200 to """{"servers":[{"server_id":"listed-server"}]}"""
        val stopper = stopper(FakeControllerClient(mapOf(SERVERS to listOf(listedResponse))), recoverAll())

        stopper.stopOrphanedServers()

        awaitCleanup("orphaned-server")
        assertEquals(0, listedServer.stops.get())
        assertEquals(1, orphanedServer.stops.get())
    }

    // The controller encodes an empty server list as null.
    @Test
    fun `stops every local server when the controller lists null servers`() {
        val firstServer = recoverRunningServer("first-server", pid = 1)
        val secondServer = recoverRunningServer("second-server", pid = 2)
        val noServersResponse = 200 to """{"count":0,"servers":null}"""
        val stopper = stopper(FakeControllerClient(mapOf(SERVERS to listOf(noServersResponse))), recoverAll())

        stopper.stopOrphanedServers()

        awaitCleanup("first-server")
        awaitCleanup("second-server")
        assertEquals(1, firstServer.stops.get())
        assertEquals(1, secondServer.stops.get())
    }

    @Test
    fun `stops nothing when the controller's list can't be read`() {
        val listedServer = recoverRunningServer("listed-server", pid = 1)
        val unreadableResponse = 200 to "<html>Bad gateway</html>"
        val stopper = stopper(FakeControllerClient(mapOf(SERVERS to listOf(unreadableResponse))), recoverAll())

        stopper.stopOrphanedServers()

        assertEquals(0, listedServer.stops.get())
    }

    @Test
    fun `checks once a minute only while NATS is connected`() {
        val controller = FakeControllerClient(mapOf(SERVERS to listOf(NO_SERVERS)))
        val stopper = stopper(controller, recoverAll())

        try {
            stopper.checkWhileNatsConnected(true)
            advanceMinutes(1)
            val checksWhileConnected = controller.requestedPaths.size
            stopper.checkWhileNatsConnected(false)
            advanceMinutes(3)
            val checksAfterDisconnecting = controller.requestedPaths.size
            stopper.checkWhileNatsConnected(true)
            advanceMinutes(1)

            assertEquals(1, checksWhileConnected)
            assertEquals(1, checksAfterDisconnecting)
            assertEquals(2, controller.requestedPaths.size)
        } finally {
            stopper.stop()
        }
    }

    // A loop restarted by the second call would check first at 90 s, and a second loop would add a check then.
    @Test
    fun `being told twice that NATS is connected keeps the first check loop`() {
        val controller = FakeControllerClient(mapOf(SERVERS to listOf(NO_SERVERS)))
        val stopper = stopper(controller, recoverAll())

        try {
            stopper.checkWhileNatsConnected(true)
            scheduler.advanceTimeBy(30.seconds)
            scheduler.runCurrent()
            stopper.checkWhileNatsConnected(true)
            scheduler.advanceTimeBy(30.seconds)
            scheduler.runCurrent()
            val checksAfterOneMinute = controller.requestedPaths.size
            advanceMinutes(1)

            assertEquals(1, checksAfterOneMinute)
            assertEquals(2, controller.requestedPaths.size)
        } finally {
            stopper.stop()
        }
    }

    @Test
    fun `keeps checking after the controller's list can't be read`() {
        val unreadableResponse = 200 to "<html>Bad gateway</html>"
        val controller = FakeControllerClient(mapOf(SERVERS to listOf(unreadableResponse, NO_SERVERS)))
        val stopper = stopper(controller, recoverAll())

        try {
            stopper.checkWhileNatsConnected(true)
            advanceMinutes(2)

            assertEquals(2, controller.requestedPaths.size)
        } finally {
            stopper.stop()
        }
    }

    private fun stopper(controller: FakeControllerClient, deployments: ServerDeployments): OrphanedServerStopper =
        OrphanedServerStopper(
            serversApi = ServersApi("http://controller", controller.client),
            networkId = "test-network",
            serverhostId = "serverhost-1",
            deployments = deployments,
            dispatcher = StandardTestDispatcher(scheduler),
        )

    // Runs every check that is due within the next [minutes] of virtual time.
    private fun advanceMinutes(minutes: Int) {
        repeat(minutes) {
            scheduler.advanceTimeBy(1.minutes)
            scheduler.runCurrent()
        }
    }

    // A stopped server is cleaned up in the background; the test waits for it before its directory is deleted.
    private fun awaitCleanup(serverId: String) {
        nats.awaitTopic("test-network.server.$serverId.cleanup-complete")
    }

    private fun recoverAll(): ServerDeployments {
        val context = testDeploymentContext(cacheRoot, nats, portFinder = portFinder)
        val hosts = mapOf(DeploymentType.LOCAL to localHost)
        val deployments = ServerDeployments(context, configuredType = DeploymentType.LOCAL, hosts = hosts)
        deployments.recoverAll()
        return deployments
    }

    // Saves a deployment the local host recovers as a running process; stopping it counts in the returned process.
    private fun recoverRunningServer(serverId: String, pid: Long): FakeProcessHost.FakeProcess {
        val port = portFinder.findAvailablePort(20_000..60_000, "test")
        portFinder.releasePort(port, "test")
        val startedAt = 1_700_000_000_000
        val cacheEntry = BasicConfigurationNode.root()
        cacheEntry.node("deployed").set(true)
        cacheEntry.node("nice-id").set(serverId)
        cacheEntry.node("port").set(port)
        cacheEntry.node("process-id").set(pid)
        cacheEntry.node("start-time").set(startedAt)
        DeploymentInformationCache(cacheRoot).save(serverId, cacheEntry)
        val process = FakeProcessHost.FakeProcess(ProcessRef(pid.toString(), startedAt))
        localHost.recoverable[process.ref] = process
        return process
    }

    private companion object {
        const val SERVERS = "/v0/servers"
        val NO_SERVERS = 200 to """{"count":0,"servers":null}"""
    }
}
