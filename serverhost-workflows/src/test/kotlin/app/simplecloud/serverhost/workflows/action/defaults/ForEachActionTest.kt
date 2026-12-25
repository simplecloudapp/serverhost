package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.executor.readVariable
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ForEachActionTest {

    private lateinit var forEachAction: ForEachAction
    private lateinit var mockAction: MockAction
    private lateinit var failingMockAction: FailingMockAction
    private lateinit var variableCapturingAction: VariableCapturingAction
    private lateinit var workflowExecutor: WorkflowExecutor

    @BeforeEach
    fun setUp() {
        forEachAction = ForEachAction()
        mockAction = MockAction()
        failingMockAction = FailingMockAction()
        variableCapturingAction = VariableCapturingAction()
        workflowExecutor = WorkflowExecutor(
            listOf(forEachAction, mockAction, failingMockAction, variableCapturingAction),
        )
    }

    private fun createStepNode(name: String, uses: String): ConfigurationNode {
        val stepNode = BasicConfigurationNode.root()
        stepNode.node("name").set(name)
        stepNode.node("uses").set(uses)
        return stepNode
    }

    @Test
    fun `runs the nested step once per item`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("tags").set(listOf("proxy", "test", "lobby"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.tags }}")
        parameters.node("as").set("tag")
        parameters.node("steps").appendListNode().from(createStepNode("mock-step", "mock"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals(3, mockAction.executeCount, "Expected 3 executions for 3 tags")
    }

    @Test
    fun `an empty array runs no step and succeeds`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("tags").set(emptyList<String>())

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.tags }}")
        parameters.node("as").set("tag")
        parameters.node("steps").appendListNode().from(createStepNode("mock-step", "mock"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success for empty array")
        assertEquals(0, mockAction.executeCount, "Should not execute for empty array")
    }

    @Test
    fun `fail-fast stops at the first failure`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("items").set(listOf("a", "b", "c"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.items }}")
        parameters.node("as").set("item")
        parameters.node("fail-fast").set(true)
        parameters.node("steps").appendListNode().from(createStepNode("failing-step", "failing-mock"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertFalse(result.success, "Expected failure")
        assertEquals(1, failingMockAction.executeCount, "Should stop after first failure with fail-fast")
    }

    @Test
    fun `without fail-fast every item runs after a failure`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("items").set(listOf("a", "b", "c"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.items }}")
        parameters.node("as").set("item")
        parameters.node("fail-fast").set(false)
        parameters.node("steps").appendListNode().from(createStepNode("failing-step", "failing-mock"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertFalse(result.success, "Expected failure")
        assertEquals(3, failingMockAction.executeCount, "Should execute all iterations without fail-fast")
    }

    @Test
    fun `the as variable holds the current item`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("tags").set(listOf("alpha", "beta", "gamma"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.tags }}")
        parameters.node("as").set("tag")
        parameters.node("steps").appendListNode().from(createStepNode("capture-step", "variable-capture"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals(listOf("alpha", "beta", "gamma"), variableCapturingAction.capturedValues)
    }

    @Test
    fun `the index-as variable holds the current index`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("items").set(listOf("x", "y", "z"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.items }}")
        parameters.node("as").set("item")
        parameters.node("index-as").set("idx")
        parameters.node("steps").appendListNode().from(createStepNode("capture-step", "variable-capture"))

        variableCapturingAction.captureIndex = true
        variableCapturingAction.indexVariableName = "idx"

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals(listOf("0", "1", "2"), variableCapturingAction.capturedIndices)
    }

    @Test
    fun `every nested step runs for each item`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("items").set(listOf("one", "two"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.items }}")
        parameters.node("as").set("item")
        parameters.node("steps").appendListNode().from(createStepNode("step1", "mock"))
        parameters.node("steps").appendListNode().from(createStepNode("step2", "mock"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals(4, mockAction.executeCount, "Expected 2 items x 2 steps = 4 executions")
    }

    @Test
    fun `a missing items parameter fails the step`() {
        val runtimeConfig = BasicConfigurationNode.root()
        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("as").set("tag")
        parameters.node("steps").appendListNode().from(createStepNode("step", "mock"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertFalse(result.success, "Expected failure for missing items")
        assertTrue(result.errorMessage?.contains("items") == true, "Error should mention 'items'")
    }

    @Test
    fun `a missing as parameter fails the step`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("tags").set(listOf("a"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.tags }}")
        parameters.node("steps").appendListNode().from(createStepNode("step", "mock"))

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertFalse(result.success, "Expected failure for missing as")
        assertTrue(result.errorMessage?.contains("as") == true, "Error should mention 'as'")
    }

    @Test
    fun `a missing steps parameter fails the step`() {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("tags").set(listOf("a"))

        val workflowConfig = WorkflowConfig(name = "test-workflow")
        val context = WorkflowContext(workflowExecutor, workflowConfig, runtimeConfig)

        val parameters = BasicConfigurationNode.root()
        parameters.node("items").set("{{ runtime.tags }}")
        parameters.node("as").set("tag")

        val stepConfig = WorkflowStepConfig(name = "foreach-test", uses = "simplecloud/foreach")

        val result = forEachAction.execute(stepConfig, parameters, context)

        assertFalse(result.success, "Expected failure for missing steps")
        assertTrue(result.errorMessage?.contains("steps") == true, "Error should mention 'steps'")
    }

    class MockAction : WorkflowAction {
        var executeCount = 0

        override fun getIdentifier() = "mock"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            executeCount++
            return ExecutionResult.success()
        }
    }

    class FailingMockAction : WorkflowAction {
        var executeCount = 0

        override fun getIdentifier() = "failing-mock"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            executeCount++
            return ExecutionResult.failure("Intentional failure")
        }
    }

    class VariableCapturingAction : WorkflowAction {
        val capturedValues = mutableListOf<String>()
        val capturedIndices = mutableListOf<String>()
        var captureIndex = false
        var indexVariableName = "idx"

        override fun getIdentifier() = "variable-capture"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            val value = context.readVariable("tag") ?: context.readVariable("item")
            if (value != null) {
                capturedValues.add(value)
            }

            if (captureIndex) {
                context.readVariable(indexVariableName)?.let { capturedIndices.add(it) }
            }

            return ExecutionResult.success()
        }
    }
}
