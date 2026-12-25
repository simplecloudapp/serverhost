package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.runtime.server.deployment.DeploymentInformationCache
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import app.simplecloud.serverhost.runtime.test.CapturingDispatcher
import app.simplecloud.serverhost.runtime.test.CapturingNatsSender
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import build.buf.gen.simplecloud.controller.v2.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.*

class ManualWorkflowRequestReceiverTest {

    @TempDir
    lateinit var cacheRoot: Path

    @Test
    fun `subscribes to exact manual workflow subject`() {
        val capturingDispatcher = CapturingDispatcher()
        val receiver = createReceiver()

        receiver.subscribe(capturingDispatcher.dispatcher)

        assertEquals(
            setOf("network-a.serverhost.host-a.workflow.manual"),
            capturingDispatcher.subscriptions(),
        )
    }

    @Test
    fun `rejects malformed protobuf request`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport()
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = byteArrayOf(1, 2, 3, 4),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertFalse(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("Failed to parse request"))
    }

    @Test
    fun `rejects request when server_id is missing`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport()
        receiver.subscribe(dispatcher.dispatcher)

        val request = ExecuteManualWorkflowRequest.newBuilder()
            .setWorkflowId("manual.cleanup")
            .setScope(ManualWorkflowScope.MANUAL_WORKFLOW_SCOPE_SERVER)
            .setStartServerRequest(createStartServerRequest("server-a"))
            .build()

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = request.toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertFalse(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("server_id"))
    }

    @Test
    fun `rejects request when workflow_id is missing`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport()
        receiver.subscribe(dispatcher.dispatcher)

        val request = ExecuteManualWorkflowRequest.newBuilder()
            .setServerId("server-a")
            .setScope(ManualWorkflowScope.MANUAL_WORKFLOW_SCOPE_SERVER)
            .setStartServerRequest(createStartServerRequest("server-a"))
            .build()

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = request.toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertFalse(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("workflow_id"))
    }

    @Test
    fun `rejects request when start_server_request is missing`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport()
        receiver.subscribe(dispatcher.dispatcher)

        val request = ExecuteManualWorkflowRequest.newBuilder()
            .setServerId("server-a")
            .setWorkflowId("manual.cleanup")
            .setScope(ManualWorkflowScope.MANUAL_WORKFLOW_SCOPE_SERVER)
            .build()

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = request.toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertFalse(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("start_server_request"))
    }

    @Test
    fun `rejects request when server ids mismatch`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport()
        receiver.subscribe(dispatcher.dispatcher)

        val request = createManualWorkflowRequest(
            serverId = "server-a",
            startServerRequest = createStartServerRequest("server-b"),
        )

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = request.toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertFalse(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("does not match"))
    }

    @Test
    fun `uses runtime config from cache when available`() {
        val serverId = "server-a"
        val cachedRuntimeConfig = BasicConfigurationNode.root()
        cachedRuntimeConfig.node("server-id").set(serverId)
        cachedRuntimeConfig.node("port").set(25565)
        cachedRuntimeConfig.node("dynamic-ports", "simple-voice-chat").set(24454)
        cachedRuntimeConfig.node("runtime-source").set("cache")
        DeploymentInformationCache(cacheRoot).save(serverId, cachedRuntimeConfig)
        assertTrue(Files.exists(cacheRoot.resolve("deployment/$serverId.yml")))

        val capturedRuntimeSource = AtomicReference<String?>()
        val capturedDynamicPorts = AtomicReference<Map<String, Int>?>()
        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, runtimeConfig, contextInitializer ->
            capturedRuntimeSource.set(runtimeConfig.node("runtime-source").string)
            val result = workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success())
            val startServerInformation = result.context.get<StartServerInformation>("server-start-information")
            capturedDynamicPorts.set(startServerInformation?.dynamicPorts)
            result
        }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest(serverId = serverId).toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertTrue(acknowledgment.accepted)
        assertTrue(acknowledgment.success)
        assertEquals("cache", capturedRuntimeSource.get())
        assertEquals(mapOf("simple-voice-chat" to 24_454), capturedDynamicPorts.get())
    }

    @Test
    fun `falls back to start_server_request runtime config when cache is unavailable`() {
        val capturedServerId = AtomicReference<String?>()

        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, runtimeConfig, contextInitializer ->
            capturedServerId.set(runtimeConfig.node("server-id").string)
            workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success())
        }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest(serverId = "server-fallback").toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertTrue(acknowledgment.accepted)
        assertTrue(acknowledgment.success)
        assertEquals("server-fallback", capturedServerId.get())
    }

    @Test
    fun `returns accepted true success false when workflow resolution returns null`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, _, _ -> null }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest(serverId = "server-a", workflowId = "manual.unknown").toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertTrue(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("Workflow not found"))
    }

    @Test
    fun `returns accepted true success false when execution throws`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, _, _ ->
            throw IllegalStateException("boom")
        }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest().toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertTrue(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("boom"))
    }

    @Test
    fun `returns accepted true success false when workflow execution result fails`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, runtimeConfig, contextInitializer ->
            workflowResult(runtimeConfig, contextInitializer, ExecutionResult.failure("step setup failed"))
        }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest().toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertTrue(acknowledgment.accepted)
        assertFalse(acknowledgment.success)
        assertTrue(acknowledgment.errorMessage.contains("step setup failed"))
    }

    @Test
    fun `returns accepted true success true when workflow execution succeeds`() {
        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, runtimeConfig, contextInitializer ->
            workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success(42))
        }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest(serverId = "server-ok", workflowId = "manual.cleanup").toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertTrue(acknowledgment.accepted)
        assertTrue(acknowledgment.success)
        assertEquals("server-ok", acknowledgment.serverId)
        assertEquals("manual.cleanup", acknowledgment.workflowId)
        assertTrue(acknowledgment.timestamp > 0)
        assertEquals(42, acknowledgment.durationMs)
    }

    @Test
    fun `context initializer sets server-start-information and plugins`() {
        val capturedStartServerInformation = AtomicReference<StartServerInformation?>()
        val capturedPlugins = AtomicReference<Array<Plugin>?>()

        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, runtimeConfig, contextInitializer ->
            val result = workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success())
            capturedStartServerInformation.set(result.context.get("server-start-information"))
            capturedPlugins.set(result.context.get("plugins"))
            result
        }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest(serverId = "server-context").toByteArray(),
            replyTo = "reply.manual",
        )

        val acknowledgment = parseLastAck(sender)
        assertTrue(acknowledgment.accepted)
        assertTrue(acknowledgment.success)
        val startServerInformation = assertNotNull(capturedStartServerInformation.get())
        val plugins = assertNotNull(capturedPlugins.get())
        assertEquals("server-context", startServerInformation.startServerRequest.serverId)
        assertEquals(listOf("ExamplePlugin"), plugins.map { plugin -> plugin.name })
    }

    @Test
    fun `manual workflows read the server's variables as environment variables`() {
        val capturedServerName = AtomicReference<String?>()

        val (receiver, sender, dispatcher) = createReceiverWithTransport { _, runtimeConfig, contextInitializer ->
            val result = workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success())
            capturedServerName.set(result.context.getContextNode().node("env", "SIMPLECLOUD_SERVER_NAME").string)
            result
        }
        receiver.subscribe(dispatcher.dispatcher)

        dispatcher.dispatch(
            subject = "network-a.serverhost.host-a.workflow.manual",
            data = createManualWorkflowRequest(serverId = "server-context").toByteArray(),
            replyTo = "reply.manual",
        )

        assertTrue(parseLastAck(sender).success)
        assertEquals("Lobby-1", capturedServerName.get())
    }

    @Test
    fun `returns to the NATS dispatcher before the workflow finishes`() {
        val workflowMayFinish = CountDownLatch(1)
        val sender = CapturingNatsSender()
        val receiver = createReceiverWithDefaultDispatcher(sender) { _, runtimeConfig, contextInitializer ->
            workflowMayFinish.await(10, TimeUnit.SECONDS)
            workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success())
        }
        val dispatcher = CapturingDispatcher()
        receiver.subscribe(dispatcher.dispatcher)

        try {
            dispatcher.dispatch(
                subject = "network-a.serverhost.host-a.workflow.manual",
                data = createManualWorkflowRequest().toByteArray(),
                replyTo = "reply.manual",
            )
            val publishedBeforeTheWorkflowFinished = sender.published().size
            workflowMayFinish.countDown()

            assertEquals(0, publishedBeforeTheWorkflowFinished)
            awaitAcks(sender, count = 1)
            assertTrue(parseLastAck(sender).success)
        } finally {
            receiver.stop()
        }
    }

    @Test
    fun `runs one workflow at a time`() {
        val firstWorkflowMayFinish = CountDownLatch(1)
        val startedWorkflows = AtomicInteger()
        val sender = CapturingNatsSender()
        val receiver = createReceiverWithDefaultDispatcher(sender) { _, runtimeConfig, contextInitializer ->
            startedWorkflows.incrementAndGet()
            firstWorkflowMayFinish.await(10, TimeUnit.SECONDS)
            workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success())
        }
        val dispatcher = CapturingDispatcher()
        receiver.subscribe(dispatcher.dispatcher)

        try {
            dispatcher.dispatch(
                subject = "network-a.serverhost.host-a.workflow.manual",
                data = createManualWorkflowRequest(serverId = "server-a").toByteArray(),
                replyTo = "reply.first",
            )
            dispatcher.dispatch(
                subject = "network-a.serverhost.host-a.workflow.manual",
                data = createManualWorkflowRequest(serverId = "server-b").toByteArray(),
                replyTo = "reply.second",
            )
            awaitCondition { startedWorkflows.get() >= 1 }
            // Gives a second workflow time to start if the receiver ran two at once.
            Thread.sleep(200)
            val startedWhileTheFirstRuns = startedWorkflows.get()
            firstWorkflowMayFinish.countDown()
            awaitAcks(sender, count = 2)

            assertEquals(1, startedWhileTheFirstRuns)
            assertEquals(2, startedWorkflows.get())
        } finally {
            receiver.stop()
        }
    }

    @Test
    fun `stop drops queued requests without a reply and lets the running workflow finish`() {
        val firstWorkflowStarted = CountDownLatch(1)
        val workflowMayFinish = CountDownLatch(1)
        val startedWorkflows = AtomicInteger()
        val workflowThread = Executors.newSingleThreadExecutor()
        val sender = CapturingNatsSender()
        val receiver = ManualWorkflowRequestReceiver(
            cachePath = cacheRoot,
            networkId = "network-a",
            serverHostId = "host-a",
            natsSender = sender,
            executor = { _, runtimeConfig, contextInitializer ->
                startedWorkflows.incrementAndGet()
                firstWorkflowStarted.countDown()
                workflowMayFinish.await(10, TimeUnit.SECONDS)
                workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success())
            },
            workflowDispatcher = workflowThread.asCoroutineDispatcher(),
        )
        val dispatcher = CapturingDispatcher()
        receiver.subscribe(dispatcher.dispatcher)

        try {
            val request = createManualWorkflowRequest().toByteArray()
            dispatcher.dispatch("network-a.serverhost.host-a.workflow.manual", request, "reply.running")
            assertTrue(firstWorkflowStarted.await(5, TimeUnit.SECONDS))
            dispatcher.dispatch("network-a.serverhost.host-a.workflow.manual", request, "reply.queued")
            receiver.stop()
            workflowMayFinish.countDown()
            // The thread runs its tasks in order, so the queued request has had its turn once this one has run.
            workflowThread.submit {}.get(5, TimeUnit.SECONDS)

            val replySubjects = sender.published().map { message -> message.subject }
            assertEquals(listOf("reply.running"), replySubjects)
            assertEquals(1, startedWorkflows.get())
        } finally {
            workflowThread.shutdownNow()
        }
    }

    private fun awaitAcks(sender: CapturingNatsSender, count: Int) {
        awaitCondition { sender.published().size >= count }
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        assertTrue(condition(), "Timed out waiting")
    }

    // Uses the receiver's own one-at-a-time dispatcher, which the other tests replace to run requests on their thread.
    private fun createReceiverWithDefaultDispatcher(
        sender: CapturingNatsSender,
        executor: ManualWorkflowExecutor,
    ): ManualWorkflowRequestReceiver {
        return ManualWorkflowRequestReceiver(
            cachePath = cacheRoot,
            networkId = "network-a",
            serverHostId = "host-a",
            natsSender = sender,
            executor = executor,
        )
    }

    private fun createReceiver(
        executor: ManualWorkflowExecutor = ManualWorkflowExecutor { workflowId, runtimeConfig, contextInitializer ->
            workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success(25), workflowId)
        },
        sender: CapturingNatsSender = CapturingNatsSender(),
    ): ManualWorkflowRequestReceiver {
        return ManualWorkflowRequestReceiver(
            cachePath = cacheRoot,
            networkId = "network-a",
            serverHostId = "host-a",
            natsSender = sender,
            executor = executor,
            // Runs each request on the dispatching thread, so that the reply is published when dispatch returns.
            workflowDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun createReceiverWithTransport(
        executor: ManualWorkflowExecutor = ManualWorkflowExecutor { workflowId, runtimeConfig, contextInitializer ->
            workflowResult(runtimeConfig, contextInitializer, ExecutionResult.success(25), workflowId)
        },
    ): Triple<ManualWorkflowRequestReceiver, CapturingNatsSender, CapturingDispatcher> {
        val sender = CapturingNatsSender()
        val receiver = createReceiver(executor, sender)
        val dispatcher = CapturingDispatcher()
        return Triple(receiver, sender, dispatcher)
    }

    private fun parseLastAck(sender: CapturingNatsSender): ExecuteManualWorkflowAcknowledgment {
        val lastPublished = sender.published().lastOrNull()
            ?: error("Expected an acknowledgment to be published")
        return ExecuteManualWorkflowAcknowledgment.parseFrom(lastPublished.data)
    }

    private fun createManualWorkflowRequest(
        serverId: String = "server-a",
        workflowId: String = "manual.cleanup",
        startServerRequest: StartServerRequest = createStartServerRequest(serverId),
    ): ExecuteManualWorkflowRequest {
        return ExecuteManualWorkflowRequest.newBuilder()
            .setServerId(serverId)
            .setWorkflowId(workflowId)
            .setScope(ManualWorkflowScope.MANUAL_WORKFLOW_SCOPE_SERVER)
            .setStartServerRequest(startServerRequest)
            .build()
    }

    private fun createStartServerRequest(serverId: String): StartServerRequest {
        val plugin = Plugin.newBuilder()
            .setId("plugin-1")
            .setName("ExamplePlugin")
            .setSourceType("URL")
            .setSourceValue("https://example.com/plugin.jar")
            .build()

        val baseConfig = BaseServerConfig.newBuilder()
            .setName("Lobby")
            .setType(ServerType.SERVER_TYPE_PROXY)
            .addPlugins(plugin)
            .build()

        val serverGroupConfig = ServerGroupConfig.newBuilder()
            .setBaseConfig(baseConfig)
            .build()

        return StartServerRequest.newBuilder()
            .setMcNetworkId("network-a")
            .setServerId(serverId)
            .setServerGroup(serverGroupConfig)
            .setNumericalId(1)
            .build()
    }

    // Runs [contextInitializer] on a new context, as a workflow does, and returns [result] for it.
    private fun workflowResult(
        runtimeConfig: ConfigurationNode,
        contextInitializer: (context: WorkflowContext) -> Unit,
        result: ExecutionResult,
        workflowId: String = "manual.cleanup",
    ): WorkflowExecutionResult {
        val context = WorkflowContext(
            workflowExecutor = WorkflowExecutor(emptyList()),
            workflowConfig = WorkflowConfig(name = workflowId, steps = emptyList()),
            runtimeConfig = runtimeConfig,
        )
        contextInitializer(context)
        val startTimeMs = 1_000L
        return WorkflowExecutionResult(
            context = context,
            result = result,
            startTimeMs = startTimeMs,
            endTimeMs = startTimeMs + result.executionDurationMs,
        )
    }
}
