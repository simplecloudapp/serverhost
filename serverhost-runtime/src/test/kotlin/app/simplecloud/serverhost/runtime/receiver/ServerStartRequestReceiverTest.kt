package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.server.deployment.FakeProcessHost
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.test.CapturingDispatcher
import app.simplecloud.serverhost.runtime.test.CapturingNatsSender
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.StartServerAcknowledgment
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerStartRequestReceiverTest {

    @TempDir
    lateinit var cacheRoot: Path

    private val sender = CapturingNatsSender()
    private val capturingDispatcher = CapturingDispatcher()
    private val deploymentDispatcher = StandardTestDispatcher()
    private val localHost = FakeProcessHost(DeploymentType.LOCAL)
    private val deployments by lazy {
        val context = testDeploymentContext(cacheRoot, sender)
        ServerDeployments(context, DeploymentType.LOCAL, mapOf(DeploymentType.LOCAL to localHost))
    }

    @Test
    fun `rejects a request that can't be parsed`() {
        subscribeReceiver()

        dispatchStartRequest(byteArrayOf(1, 2, 3, 4))

        val reply = singleReply()
        assertFalse(reply.accepted)
        assertEquals("unknown", reply.serverId)
        assertTrue(reply.errorMessage.startsWith("Failed to parse request"))
    }

    @Test
    fun `rejects a server that is already running`() {
        deployments.create(startRequest("server-1", numericalId = 1))
        subscribeReceiver()

        dispatchStartRequest(startRequest("server-1", numericalId = 1).toByteArray())

        val reply = singleReply()
        assertFalse(reply.accepted)
        assertEquals("Server with ID server-1 is already running", reply.errorMessage)
    }

    @Test
    fun `rejects a server whose deployment can't be created`() {
        deployments.create(startRequest("server-1", numericalId = 1))
        subscribeReceiver()

        dispatchStartRequest(startRequest("server-2", numericalId = 1).toByteArray())

        val reply = singleReply()
        assertFalse(reply.accepted)
        assertEquals("server-2", reply.serverId)
        assertTrue(reply.errorMessage.startsWith("Failed to create deployment"))
    }

    @Test
    fun `accepts the request before the server is deployed`() {
        subscribeReceiver()

        dispatchStartRequest(startRequest("server-1", numericalId = 1).toByteArray())
        val publishedBeforeDeploying = sender.published().map { message -> message.subject }
        deploymentDispatcher.scheduler.advanceUntilIdle()
        val publishedAfterDeploying = sender.published().map { message -> message.subject }

        assertEquals(listOf(REPLY_SUBJECT), publishedBeforeDeploying)
        assertTrue(singleReply().accepted)
        assertTrue(publishedAfterDeploying.any { subject -> subject.startsWith("test-network.server.server-1.") })
    }

    @Test
    fun `warns when a start request has no reply subject`() {
        subscribeReceiver()

        val warnings = startRecordingWarnings(ServerStartRequestReceiver::class.java).use { recorded ->
            capturingDispatcher.dispatch(START_SUBJECT, startRequest("server-1", numericalId = 1).toByteArray())
            recorded.messages.toList()
        }

        val warning = warnings.single()
        assertTrue(warning.startsWith("Can't reply to the start request for server server-1 without a reply subject"))
        assertEquals(emptyList(), sender.published())
    }

    private fun subscribeReceiver() {
        val receiver = ServerStartRequestReceiver(
            networkId = "network-a",
            serverHostId = "host-a",
            natsSender = sender,
            deployments = deployments,
            deploymentDispatcher = deploymentDispatcher,
        )
        receiver.subscribe(capturingDispatcher.dispatcher)
    }

    private fun dispatchStartRequest(data: ByteArray) {
        capturingDispatcher.dispatch(START_SUBJECT, data, REPLY_SUBJECT)
    }

    private fun singleReply(): StartServerAcknowledgment {
        val reply = sender.published().single { message -> message.subject == REPLY_SUBJECT }
        return StartServerAcknowledgment.parseFrom(reply.data)
    }

    private fun startRequest(serverId: String, numericalId: Int): StartServerRequest {
        val baseConfig = BaseServerConfig.newBuilder().setName("Lobby").build()
        val group = ServerGroupConfig.newBuilder().setBaseConfig(baseConfig).build()
        return StartServerRequest.newBuilder()
            .setServerId(serverId)
            .setNumericalId(numericalId)
            .setServerGroup(group)
            .build()
    }

    private companion object {
        const val START_SUBJECT = "network-a.serverhost.host-a.start"
        const val REPLY_SUBJECT = "reply.start"
    }
}
