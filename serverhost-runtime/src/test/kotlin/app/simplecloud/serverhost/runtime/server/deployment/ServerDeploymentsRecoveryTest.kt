package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.ProcessRef
import app.simplecloud.serverhost.runtime.server.deployment.port.PortFinder
import app.simplecloud.serverhost.runtime.test.RecordingNatsSender
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ServerDeploymentsRecoveryTest {

    private val portFinder = PortFinder()
    private val cacheRoot = Files.createTempDirectory("deployment-cache")
    private val portOwnersToRelease = mutableMapOf<Int, String>()
    private val nats = RecordingNatsSender()
    private val localHost = FakeProcessHost(DeploymentType.LOCAL)
    private val dockerHost = FakeProcessHost(DeploymentType.DOCKER)
    private val deployments = ServerDeployments(
        testDeploymentContext(cacheRoot, nats, portFinder = portFinder),
        configuredType = DeploymentType.LOCAL,
        hosts = mapOf(DeploymentType.LOCAL to localHost, DeploymentType.DOCKER to dockerHost),
    )

    @AfterTest
    fun cleanup() {
        portOwnersToRelease.forEach { (port, owner) -> portFinder.releasePort(port, owner) }
        Files.walk(cacheRoot)
            .sorted(Comparator.reverseOrder())
            .forEach { it.deleteIfExists() }
    }

    @Test
    fun `deletes cache entries without the deployed flag`() {
        val serverId = UUID.randomUUID().toString()
        DeploymentInformationCache(cacheRoot).save(serverId, BasicConfigurationNode.root())
        localHost.beforeRecover.set { error("must not be recovered when the deployed flag is missing") }

        deployments.recoverAll()

        assertFalse(deploymentFile(serverId).exists())
        assertTrue(deployments.listAll().isEmpty())
    }

    // The serverhost stopped after placing the files but before the process was recorded.
    @Test
    fun `deletes the placed files of a cache entry without a process record`() {
        val serverId = UUID.randomUUID().toString()
        val serverDirectory = Files.createDirectories(cacheRoot.resolve("running/persistent/Lobby"))
        listOf("PAPER.jar", "start-wrapper", "server.properties").forEach { name ->
            Files.writeString(serverDirectory.resolve(name), name)
        }
        val entry = BasicConfigurationNode.root()
        entry.node("server-dir").set(serverDirectory.toString())
        entry.writePlacedFiles(listOf("PAPER.jar", "start-wrapper"))
        DeploymentInformationCache(cacheRoot).save(serverId, entry)
        localHost.beforeRecover.set { error("must not be recovered without a process record") }

        deployments.recoverAll()

        assertEquals(listOf(serverDirectory.resolve("server.properties")), serverDirectory.listDirectoryEntries())
        assertFalse(deploymentFile(serverId).exists())
        assertTrue(deployments.listAll().isEmpty())
    }

    @Test
    fun `deletes the cache entry and reserves no ports when the process can't be recovered`() {
        val serverId = UUID.randomUUID().toString()
        val ports = findAvailablePorts(2)
        val config = cacheEntry(ports[0]).apply { node("dynamic-ports", "simple-voice-chat").set(ports[1]) }
        DeploymentInformationCache(cacheRoot).save(serverId, config)
        localHost.beforeRecover.set { throw IllegalStateException("forced recovery failure") }

        deployments.recoverAll()

        assertFalse(deploymentFile(serverId).exists())
        assertTrue(deployments.listAll().isEmpty())
        ports.forEach { port ->
            assertEquals(port, portFinder.findAvailablePort(port..port, TEST_OWNER))
            portOwnersToRelease[port] = TEST_OWNER
        }
    }

    @Test
    fun `gives a shared port to the running deployment and cleans up the exited one without releasing it`() {
        val port = findAvailablePorts(1).single()
        val exitedId = saveRecoverable(port, pid = 1, startedAt = 2_000, alive = false)
        val runningId = saveRecoverable(port, pid = 2, startedAt = 1_000, alive = true)
        portOwnersToRelease[port] = runningId

        deployments.recoverAll()

        nats.awaitTopic("test-network.server.$exitedId.cleanup-complete")
        assertEquals(listOf(runningId), deployments.listAll().map { it.serverId })
        assertEquals(setOf(port), portFinder.reservePorts(listOf(port), TEST_OWNER))
    }

    @Test
    fun `recovers both running deployments of a shared port and gives it to the newer one`() {
        val port = findAvailablePorts(1).single()
        val olderId = saveRecoverable(port, pid = 1, startedAt = 1_000, alive = true)
        val newerId = saveRecoverable(port, pid = 2, startedAt = 2_000, alive = true)
        portOwnersToRelease[port] = newerId

        deployments.recoverAll()

        assertEquals(setOf(olderId, newerId), deployments.listAll().map { it.serverId }.toSet())
        assertNotNull(deployments.get(olderId)).stop()
        nats.awaitTopic("test-network.server.$olderId.cleanup-complete")
        assertEquals(setOf(port), portFinder.reservePorts(listOf(port), TEST_OWNER))
    }

    @Test
    fun `recovers a deployment whose port another server owns and leaves the port with that server`() {
        val port = findAvailablePorts(1).single()
        assertTrue(portFinder.reservePorts(listOf(port), OTHER_OWNER).isEmpty())
        portOwnersToRelease[port] = OTHER_OWNER
        val serverId = saveRecoverable(port, pid = 1, startedAt = 1_000, alive = true)

        deployments.recoverAll()

        assertNotNull(deployments.get(serverId)).stop()
        nats.awaitTopic("test-network.server.$serverId.cleanup-complete")
        assertEquals(setOf(port), portFinder.reservePorts(listOf(port), TEST_OWNER))
    }

    @Test
    fun `recovers running deployments and stops those of another deployment type`() {
        val port = findAvailablePorts(1).single()
        val serverId = UUID.randomUUID().toString()
        DeploymentInformationCache(cacheRoot).save(
            serverId,
            cacheEntry(port).apply { node("deployment-type").set("DOCKER") },
        )

        deployments.recoverAll()

        assertEquals(1, dockerHost.process.stops.get())
        nats.awaitTopic("test-network.server.$serverId.cleanup-complete")
        assertTrue(deployments.listAll().isEmpty())
    }

    // Serverhosts before the short container ID recorded containers without `process-id`. The bundled cleanup names its
    // log archive folder by it.
    @Test
    fun `saves the short container ID of a container recorded by an earlier serverhost`() {
        val port = findAvailablePorts(1).single()
        val serverId = UUID.randomUUID().toString()
        val containerId = "3f2a9c4b5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f7a8"
        val oldRecord = cacheEntry(port).apply {
            node("deployment-type").set("DOCKER")
            node("container-id").set(containerId)
            removeChild("process-id")
        }
        DeploymentInformationCache(cacheRoot).save(serverId, oldRecord)
        portOwnersToRelease[port] = serverId
        val dockerDeployments = ServerDeployments(
            testDeploymentContext(cacheRoot, nats, portFinder = portFinder),
            configuredType = DeploymentType.DOCKER,
            hosts = mapOf(DeploymentType.LOCAL to localHost, DeploymentType.DOCKER to dockerHost),
        )

        dockerDeployments.recoverAll()

        val savedRecord = DeploymentInformationCache(cacheRoot).get(serverId)
        assertEquals("3f2a9c4b5d6e", savedRecord.node("process-id").string)
        assertEquals(containerId, savedRecord.node("container-id").string)
        assertEquals(listOf(serverId), dockerDeployments.listAll().map { it.serverId })
    }

    // Serverhosts before `start-failed` didn't write it. A stop step guarded by `{{ runtime.start-failed }}` would see the
    // template's text.
    @Test
    fun `a recovered server whose entry an earlier serverhost wrote didn't fail to start`() {
        val port = findAvailablePorts(1).single()
        val serverId = saveRecoverable(port, pid = 1, startedAt = 1_000, alive = true)
        portOwnersToRelease[port] = serverId

        deployments.recoverAll()

        val savedEntry = DeploymentInformationCache(cacheRoot).get(serverId)
        assertEquals(false, savedEntry.node(START_FAILED).get(Boolean::class.java))
    }

    // Saving the start-failed value that an earlier serverhost didn't write fails because the cache directory is
    // read-only. Recovery must not take that for a process it can't recover and delete the running server's entry.
    @Test
    fun `a recovered server whose entry can't be saved again is recovered all the same`() {
        val port = findAvailablePorts(1).single()
        val serverId = saveRecoverable(port, pid = 1, startedAt = 1_000, alive = true)
        portOwnersToRelease[port] = serverId
        val cacheDirectory = cacheRoot.resolve("deployment").toFile()

        cacheDirectory.setWritable(false)
        try {
            deployments.recoverAll()
        } finally {
            cacheDirectory.setWritable(true)
        }

        assertEquals(listOf(serverId), deployments.listAll().map { it.serverId })
        assertFalse(DeploymentInformationCache(cacheRoot).get(serverId).hasChild(START_FAILED))
    }

    // Deleting the stale entry fails because the cache directory is read-only.
    @Test
    fun `an entry that can't be deleted doesn't keep the others from being recovered`() {
        val port = findAvailablePorts(1).single()
        val unstartedId = UUID.randomUUID().toString()
        DeploymentInformationCache(cacheRoot).save(unstartedId, BasicConfigurationNode.root())
        val runningId = saveRecoverable(port, pid = 1, startedAt = 1_000, alive = true)
        portOwnersToRelease[port] = runningId
        val cacheDirectory = cacheRoot.resolve("deployment").toFile()

        cacheDirectory.setWritable(false)
        try {
            deployments.recoverAll()
        } finally {
            cacheDirectory.setWritable(true)
        }

        assertEquals(listOf(runningId), deployments.listAll().map { it.serverId })
        assertTrue(deploymentFile(unstartedId).exists())
    }

    private fun cacheEntry(port: Int, pid: Long = 4242, startedAt: Long = 1_700_000_000_000) =
        BasicConfigurationNode.root().apply {
            node("deployed").set(true)
            node("nice-id").set("lobby-1")
            node("port").set(port)
            node("process-id").set(pid)
            node("container-id").set("container-abc")
            node("start-time").set(startedAt)
        }

    // Saves a cache entry whose process the local host recovers as running or as exited.
    private fun saveRecoverable(port: Int, pid: Long, startedAt: Long, alive: Boolean): String {
        val serverId = UUID.randomUUID().toString()
        DeploymentInformationCache(cacheRoot).save(serverId, cacheEntry(port, pid, startedAt))
        val ref = ProcessRef(pid.toString(), startedAt)
        val process = FakeProcessHost.FakeProcess(ref)
        if (!alive) process.exit.complete(null)
        localHost.recoverable[ref] = process
        return serverId
    }

    private fun findAvailablePorts(count: Int): List<Int> {
        val ports = List(count) { portFinder.findAvailablePort(20_000..60_000, TEST_OWNER) }
        portFinder.releasePorts(ports, TEST_OWNER)
        return ports
    }

    private fun deploymentFile(serverId: String): Path = cacheRoot.resolve("deployment/$serverId.yml")

    private companion object {
        private const val TEST_OWNER = "test"
        private const val OTHER_OWNER = "other-server"
    }
}
