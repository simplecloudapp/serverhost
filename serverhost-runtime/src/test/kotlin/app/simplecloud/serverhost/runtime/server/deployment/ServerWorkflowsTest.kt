package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.action.ApplySecretsAction
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.port.DynamicPortRequirementAllocator
import app.simplecloud.serverhost.runtime.server.deployment.port.PortFinder
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPortAllocator
import app.simplecloud.serverhost.runtime.test.startRecordingInfo
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import app.simplecloud.serverhost.runtime.test.testDeploymentContext
import app.simplecloud.serverhost.workflows.ContextSectionSource
import app.simplecloud.serverhost.workflows.Workflows
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.repository.WorkflowRepository
import build.buf.gen.simplecloud.controller.v2.BaseServerConfig
import build.buf.gen.simplecloud.controller.v2.PersistentServerConfig
import build.buf.gen.simplecloud.controller.v2.ServerGroupConfig
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import build.buf.gen.simplecloud.controller.v2.WorkflowConfig
import build.buf.gen.simplecloud.controller.v2.WorkflowTriggers
import kotlinx.coroutines.CoroutineScope
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerWorkflowsTest {

    @TempDir
    lateinit var cachePath: Path

    private val environmentRecorder = EnvironmentRecorder()
    private var workflowRepository: WorkflowRepository? = null

    private val workflows: ServerWorkflows by lazy {
        val portFinder = PortFinder()
        val portAllocator = ServerPortAllocator(DEFAULT_PORTS, portFinder, SERVER_ID)
        val context = testDeploymentContext(cachePath, workflows = createWorkflows(), portFinder = portFinder)
        ServerWorkflows(SERVER_ID, DeploymentType.LOCAL, context, portAllocator)
    }

    @AfterEach
    fun closeWorkflowRepository() {
        workflowRepository?.close()
    }

    // A start that failed before the start workflows, such as in the port allocation, saved no workflows.
    @Test
    fun `an entry without deployment information runs no stop workflows, with a warning`() {
        val entryWithoutWorkflows = BasicConfigurationNode.root()

        val warnings = startRecordingWarnings(ServerWorkflows::class.java)
        val succeeded = warnings.use { workflows.runStopWorkflows(entryWithoutWorkflows) }

        assertTrue(succeeded)
        val expected = "Not running stop workflows for server $SERVER_ID: no deployment information was saved"
        assertEquals(listOf(expected), warnings.messages)
    }

    @Test
    fun `an entry without stop workflows runs none, which is logged as info`() {
        val entryWithoutStopWorkflows = BasicConfigurationNode.root()
        entryWithoutStopWorkflows.node("workflows", "when", "start").setList(String::class.java, listOf("setup"))

        val warnings = startRecordingWarnings(ServerWorkflows::class.java)
        val infoLines = startRecordingInfo(ServerWorkflows::class.java)
        val succeeded = infoLines.use { warnings.use { workflows.runStopWorkflows(entryWithoutStopWorkflows) } }

        assertTrue(succeeded)
        assertEquals(listOf("No stop workflows defined for server $SERVER_ID"), infoLines.messages)
        assertEquals(emptyList(), warnings.messages)
    }

    @Test
    fun `server files read the server's variables as environment variables, over network ones of the same name`() {
        val serverDirectory = cachePath.resolve("running/Lobby-7").createDirectories()
        val file = serverDirectory.resolve("plugins/Example/config.properties")
        file.parent.createDirectories()
        file.writeText(
            """
            server={{ env.SIMPLECLOUD_GROUP }}-{{ env.SIMPLECLOUD_NUMERICAL_ID }}
            port={{ env.SIMPLECLOUD_PORT }}
            motd={{ env.MOTD }}
            tier={{ env.SIMPLECLOUD_tier }}
            """.trimIndent(),
        )
        val information = StartServerInformation(groupServerRequest(), port = 25565)

        workflows.runStartWorkflows(information, serverDirectory)

        val expected = """
            server=Lobby-7
            port=25565
            motd=Welcome
            tier=premium
        """.trimIndent()
        assertEquals(expected, file.readText())
    }

    @Test
    fun `start workflows read the server's name, with the numerical ID only for a group's server`() {
        val groupServer = StartServerInformation(groupServerRequest(START_WORKFLOW), port = 25565)
        val persistentServer = StartServerInformation(persistentServerRequest(START_WORKFLOW), port = 25566)

        workflows.runStartWorkflows(groupServer, cachePath.resolve("running/Lobby-7"))
        workflows.runStartWorkflows(persistentServer, cachePath.resolve("persistent/CityBuild"))

        assertEquals(listOf<String?>("Lobby-7", "CityBuild"), environmentRecorder.serverNames)
    }

    @Test
    fun `server files read the dynamic ports the start workflows allocated`() {
        val serverDirectory = cachePath.resolve("running/Lobby-7").createDirectories()
        val file = serverDirectory.resolve("voice.properties")
        file.writeText("port={{ env.SIMPLECLOUD_dynamic-port-voicechat }}")
        val information = StartServerInformation(groupServerRequest(ALLOCATE_WORKFLOW), port = 25565)

        workflows.runStartWorkflows(information, serverDirectory)

        val allocatedPort = information.dynamicPorts.getValue("voicechat")
        assertEquals("port=$allocatedPort", file.readText())
    }

    // Workflows with the network variables SIMPLECLOUD_GROUP, which the server's value replaces, and MOTD, the start
    // workflow START_WORKFLOW, which records the server name it reads, and ALLOCATE_WORKFLOW, which allocates the
    // dynamic port `voicechat`.
    private fun createWorkflows(): Workflows {
        val workflowsDirectory = cachePath.resolve("workflows")
        writeWorkflow(workflowsDirectory, START_WORKFLOW, EnvironmentRecorder.IDENTIFIER)
        writeWorkflow(workflowsDirectory, ALLOCATE_WORKFLOW, VoiceChatPortAllocation.IDENTIFIER)
        val repository = WorkflowRepository(workflowsDirectory, CoroutineScope(EmptyCoroutineContext))
        workflowRepository = repository
        val actions = listOf(
            ApplySecretsAction(SecretFileAccessCoordinator()),
            environmentRecorder,
            VoiceChatPortAllocation(),
        )
        val networkVariables = BasicConfigurationNode.root().apply {
            node("SIMPLECLOUD_GROUP").set("set by the network")
            node("MOTD").set("Welcome")
        }
        val contextSections = mapOf("env" to ContextSectionSource { networkVariables })
        val workflows = Workflows(repository, actions, contextSections)
        workflows.loadAndWatchWorkflows()
        return workflows
    }

    private fun writeWorkflow(workflowsDirectory: Path, id: String, action: String) {
        val workflowFile = workflowsDirectory.resolve("$id.yml")
        workflowFile.parent.createDirectories()
        workflowFile.writeText(
            """
            name: $id
            steps:
              - name: $id
                uses: $action
            """.trimIndent(),
        )
    }

    private fun groupServerRequest(vararg startWorkflows: String): StartServerRequest {
        val baseConfig = baseConfig("Lobby", startWorkflows.toList())
        return StartServerRequest.newBuilder()
            .setServerId(SERVER_ID)
            .setNumericalId(7)
            .setServerGroup(ServerGroupConfig.newBuilder().setBaseConfig(baseConfig))
            .build()
    }

    private fun persistentServerRequest(vararg startWorkflows: String): StartServerRequest {
        val baseConfig = baseConfig("CityBuild", startWorkflows.toList())
        return StartServerRequest.newBuilder()
            .setServerId(SERVER_ID)
            .setNumericalId(1)
            .setPersistentServer(PersistentServerConfig.newBuilder().setBaseConfig(baseConfig))
            .build()
    }

    private fun baseConfig(name: String, startWorkflows: List<String>): BaseServerConfig.Builder {
        val triggers = WorkflowTriggers.newBuilder().addAllStart(startWorkflows)
        return BaseServerConfig.newBuilder()
            .setName(name)
            .putProperties("tier", "premium")
            .setWorkflows(WorkflowConfig.newBuilder().setWhen(triggers))
    }

    /** Records the `{{ env.SIMPLECLOUD_SERVER_NAME }}` of each workflow it runs in. */
    private class EnvironmentRecorder : WorkflowAction {
        val serverNames = mutableListOf<String?>()

        override fun getIdentifier(): String = IDENTIFIER

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            val serverName = context.getContextNode().node("env", "SIMPLECLOUD_SERVER_NAME").string
            serverNames.add(serverName)
            return ExecutionResult.success()
        }

        companion object {
            const val IDENTIFIER = "test/record-environment"
        }
    }

    /** Allocates the dynamic port `voicechat`, as a configurator that requires it does. */
    private class VoiceChatPortAllocation : WorkflowAction {
        override fun getIdentifier(): String = IDENTIFIER

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            val allocator = context.get<DynamicPortRequirementAllocator>(
                DynamicPortRequirementAllocator.WORKFLOW_CONTEXT_KEY,
            )
            checkNotNull(allocator).allocate(mapOf("voicechat" to VOICE_CHAT_SEARCH_START))
            return ExecutionResult.success()
        }

        companion object {
            const val IDENTIFIER = "test/allocate-voicechat-port"
        }
    }

    private companion object {
        const val SERVER_ID = "server-1"
        const val START_WORKFLOW = "test/record"
        const val ALLOCATE_WORKFLOW = "test/allocate"
        const val VOICE_CHAT_SEARCH_START = 30_050
        val DEFAULT_PORTS = 30_000..30_100
    }
}
