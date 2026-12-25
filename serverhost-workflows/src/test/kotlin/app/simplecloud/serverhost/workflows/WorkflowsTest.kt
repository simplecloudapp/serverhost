package app.simplecloud.serverhost.workflows

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.repository.WorkflowRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WorkflowsTest {

    @TempDir
    lateinit var directory: Path

    private val scope = CoroutineScope(Dispatchers.IO)
    private lateinit var repository: WorkflowRepository
    private lateinit var workflows: Workflows
    private lateinit var testAction: TestAction

    @BeforeEach
    fun setUp() {
        repository = WorkflowRepository(directory, scope)
        testAction = TestAction()
        workflows = Workflows(repository, listOf(testAction))
    }

    @AfterEach
    fun tearDown() {
        repository.close()
        scope.cancel()
    }

    @Test
    fun `executes a workflow loaded from the repository by its id`() {
        Files.createDirectories(directory.resolve("lifecycle"))
        Files.writeString(
            directory.resolve("lifecycle/start.yml"),
            """
            name: Start
            steps:
              - name: test-step
                uses: test
            """.trimIndent(),
        )
        workflows.loadAndWatchWorkflows()

        val result = workflows.executeWorkflow("lifecycle/start")

        assertNotNull(result)
        assertTrue(result.result.success)
        assertEquals(1, testAction.executeCount)
    }

    @Test
    fun `an id no workflow has gives no result`() {
        val result = workflows.executeWorkflow("non-existent-workflow")

        assertNull(result)
    }

    @Test
    fun `executes a workflow that is not in the repository`() {
        val workflowConfig = createTestWorkflowConfig()

        val result = workflows.executeWorkflow(workflowConfig)

        assertTrue(result.result.success)
        assertEquals(1, testAction.executeCount)
    }

    @Test
    fun `steps get the runtime configuration the workflow is executed with`() {
        val workflowConfig = createTestWorkflowConfig()
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("test").set("value")

        val result = workflows.executeWorkflow(workflowConfig, runtimeConfig)

        assertTrue(result.result.success)
        assertEquals(1, testAction.executeCount)
        assertEquals("value", testAction.lastRuntimeValue)
    }

    @Test
    fun `context sections are added before the per-execution initializer runs`() {
        val secrets = BasicConfigurationNode.root()
        secrets.node("TOKEN").set("decorated")
        val workflows = Workflows(repository, contextSections = mapOf("secrets" to ContextSectionSource { secrets }))
        val seenByInitializer = AtomicReference<String>()

        val result = workflows.executeWorkflow(WorkflowConfig(name = "section-test")) { context ->
            seenByInitializer.set(context.getContextNode().node("secrets", "TOKEN").string)
        }

        assertEquals("decorated", seenByInitializer.get())
        assertEquals("decorated", result.context.getContextNode().node("secrets", "TOKEN").string)
    }

    @Test
    fun `a context section that can't be read is left out and the others are added`() {
        val broken = ContextSectionSource { error("broken section") }
        val later = ContextSectionSource { BasicConfigurationNode.root().apply { set("applied") } }
        val workflows = Workflows(repository, contextSections = mapOf("broken" to broken, "later" to later))

        val result = workflows.executeWorkflow(WorkflowConfig(name = "section-failure-test"))

        assertTrue(result.context.getContextNode().node("broken").isNull)
        assertEquals("applied", result.context.getContextNode().node("later").string)
    }

    private fun createTestWorkflowConfig(): WorkflowConfig {
        val stepConfig = WorkflowStepConfig(
            name = "test-step",
            uses = "test",
        )
        return WorkflowConfig(
            name = "test-workflow",
            steps = listOf(stepConfig),
        )
    }

    /**
     * A test action for testing the workflow system.
     */
    class TestAction : WorkflowAction {
        var executeCount = 0
        var lastStepConfig: WorkflowStepConfig? = null
        var lastParameters: ConfigurationNode? = null
        var lastContext: WorkflowContext? = null
        var lastRuntimeValue: String? = null

        override fun getIdentifier(): String {
            return "test"
        }

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            executeCount++
            lastStepConfig = stepConfig
            lastParameters = parameters
            lastContext = context
            lastRuntimeValue = context.withRuntimeConfig { runtimeConfig -> runtimeConfig.node("test").string }
            return ExecutionResult.success()
        }
    }
}
