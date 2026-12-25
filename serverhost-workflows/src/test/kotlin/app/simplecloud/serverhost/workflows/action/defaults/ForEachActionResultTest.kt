package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.executor.readVariable
import org.junit.jupiter.api.Test
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals

/**
 * Pins how ForEach combines the results of its nested steps.
 */
class ForEachActionResultTest {

    private val forEachAction = ForEachAction()
    private val seen = CopyOnWriteArrayList<String>()
    private val workflowExecutor = WorkflowExecutor(
        listOf(
            forEachAction,
            ResultAction(),
            ThrowingAction(),
            RecordingAction(seen),
            OverwritingAction(),
            ParameterRecordingAction(seen),
            SleepingAction(seen),
        ),
    )

    @Test
    fun `a successful loop reports the sum of its nested step durations`() {
        val result = runForEach(listOf("a", "b"), steps = listOf(resultStep("ok", 10), resultStep("also-ok", 5)))

        assertEquals(ExecutionResult.success(30), result)
    }

    @Test
    fun `fail-fast reports the failing step with the duration so far`() {
        val result = runForEach(
            listOf("a", "b", "c"),
            steps = listOf(resultStep("ok", 10), resultStep("bad-{{ vars.item }}", 5, failure = "nope")),
        )

        assertEquals(ExecutionResult.failure("ForEach step 'bad-a' failed: nope", 15), result)
    }

    @Test
    fun `without fail-fast all iterations run and the first error is reported`() {
        val result = runForEach(
            listOf("a", "b", "c"),
            failFast = false,
            steps = listOf(resultStep("ok", 10), resultStep("bad-{{ vars.item }}", 5, failure = "nope")),
        )

        assertEquals(
            ExecutionResult.failure("ForEach completed with 3 errors: ForEach step 'bad-a' failed: nope", 45),
            result,
        )
    }

    @Test
    fun `fail-fast runs no step of the items after the failing one`() {
        val failsForB = resultStep("bad-{{ vars.item }}", 5, failure = "nope")
            .also { it.node("if").set("{{ vars.item }} == b") }

        val result = runForEach(listOf("a", "b", "c"), steps = listOf(step("record", "record"), failsForB))

        assertEquals("ForEach step 'bad-b' failed: nope", result.errorMessage)
        assertEquals(listOf("a:", "b:"), seen)
    }

    @Test
    fun `without fail-fast the steps of every item run after a failure`() {
        val failsForB = resultStep("bad-{{ vars.item }}", 5, failure = "nope")
            .also { it.node("if").set("{{ vars.item }} == b") }

        val result = runForEach(
            listOf("a", "b", "c"),
            failFast = false,
            steps = listOf(step("record", "record"), failsForB),
        )

        assertEquals(false, result.success)
        assertEquals(listOf("a:", "b:", "c:"), seen)
    }

    @Test
    fun `the loop variables are set once per item before its steps`() {
        val result = runForEach(
            listOf("a", "b"),
            indexAs = "index",
            steps = listOf(step("overwrite", "overwrite"), step("record", "record")),
        )

        assertEquals(true, result.success)
        assertEquals(listOf("changed:0", "changed:1"), seen)
    }

    @Test
    fun `numbers are iterated as strings`() {
        val result = runForEach(listOf(1, 2), steps = listOf(step("record", "record")))

        assertEquals(true, result.success)
        assertEquals(listOf("1:", "2:"), seen)
    }

    @Test
    fun `a missing nested action fails the loop`() {
        val result = runForEach(listOf("a"), steps = listOf(step("lost", "missing")))

        assertEquals("ForEach step 'lost' failed: Action not found: missing", result.errorMessage)
    }

    @Test
    fun `a nested exception fails the loop`() {
        val result = runForEach(listOf("a"), steps = listOf(step("explode", "throwing")))

        assertEquals("ForEach step 'explode' failed: Exception during execution: boom", result.errorMessage)
    }

    @Test
    fun `a nested step whose condition is false is skipped`() {
        val skipped = step("skipped", "throwing").also { it.node("if").set("{{ vars.item }} == b") }

        val result = runForEach(listOf("a"), steps = listOf(skipped))

        assertEquals(ExecutionResult.success(0), result)
    }

    @Test
    fun `a nested step whose condition is false is skipped before its action is looked up`() {
        val skipped = step("skipped", "missing").also { it.node("if").set("{{ vars.item }} == b") }

        val result = runForEach(listOf("a"), steps = listOf(skipped))

        assertEquals(ExecutionResult.success(0), result)
    }

    @Test
    fun `nested parameters reach the action as written, like those of a workflow step`() {
        val parameterStep = step("parameter", "record-parameter").also {
            it.node("with", "value").set("{{ vars.item }}")
        }

        runForEach(listOf("a"), steps = listOf(parameterStep))

        assertEquals(listOf("{{ vars.item }}"), seen)
    }

    @Test
    fun `a nested async step runs before the next nested step`() {
        val asyncStep = step("sleep", "sleep").also { it.node("async").set(true) }

        runForEach(listOf("a"), steps = listOf(asyncStep, step("record", "record")))

        assertEquals(listOf("slept", "a:"), seen)
    }

    @Test
    fun `items that are not a template expression are not iterated`() {
        val result = forEachAction.execute(
            WorkflowStepConfig(name = "foreach", uses = "simplecloud/foreach"),
            parameters(itemsExpression = "a,b", steps = listOf(step("record", "record"))),
            context(),
        )

        assertEquals(true, result.success)
        assertEquals(emptyList(), seen)
    }

    @Test
    fun `items that resolve to a scalar are not iterated`() {
        val runtime = BasicConfigurationNode.root().also { it.node("items").set("single") }

        val result = forEachAction.execute(
            WorkflowStepConfig(name = "foreach", uses = "simplecloud/foreach"),
            parameters(itemsExpression = "{{ runtime.items }}", steps = listOf(step("record", "record"))),
            context(runtime),
        )

        assertEquals(true, result.success)
        assertEquals(emptyList(), seen)
    }

    private fun runForEach(
        items: List<Any>,
        steps: List<ConfigurationNode>,
        failFast: Boolean = true,
        indexAs: String? = null,
    ): ExecutionResult {
        val runtime = BasicConfigurationNode.root().also { it.node("items").set(items) }
        val parameters = parameters("{{ runtime.items }}", steps, failFast, indexAs)
        return forEachAction.execute(
            WorkflowStepConfig(name = "foreach", uses = "simplecloud/foreach"),
            parameters,
            context(runtime),
        )
    }

    private fun parameters(
        itemsExpression: String,
        steps: List<ConfigurationNode>,
        failFast: Boolean = true,
        indexAs: String? = null,
    ): ConfigurationNode = BasicConfigurationNode.root().also { parameters ->
        parameters.node("items").set(itemsExpression)
        parameters.node("as").set("item")
        parameters.node("index-as").set(indexAs)
        parameters.node("fail-fast").set(failFast)
        steps.forEach { parameters.node("steps").appendListNode().from(it) }
    }

    private fun context(runtime: ConfigurationNode = BasicConfigurationNode.root()) =
        WorkflowContext(workflowExecutor, WorkflowConfig(name = "foreach"), runtime)

    private fun step(name: String, uses: String): ConfigurationNode = BasicConfigurationNode.root().also {
        it.node("name").set(name)
        it.node("uses").set(uses)
    }

    private fun resultStep(name: String, durationMs: Long, failure: String? = null): ConfigurationNode =
        step(name, "result").also {
            it.node("with", "duration").set(durationMs)
            it.node("with", "failure").set(failure)
        }

    private class ResultAction : WorkflowAction {
        override fun getIdentifier() = "result"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            val durationMs = parameters.node("duration").long
            val failure = parameters.node("failure").string
            return when (failure) {
                null -> ExecutionResult.success(durationMs)
                else -> ExecutionResult.failure(failure, durationMs)
            }
        }
    }

    private class ThrowingAction : WorkflowAction {
        override fun getIdentifier() = "throwing"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult = throw IllegalStateException("boom")
    }

    private class OverwritingAction : WorkflowAction {
        override fun getIdentifier() = "overwrite"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            context.setVariable("item", "changed")
            return ExecutionResult.success(1)
        }
    }

    private class RecordingAction(private val seen: MutableList<String>) : WorkflowAction {
        override fun getIdentifier() = "record"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            seen.add("${context.readVariable("item")}:${context.readVariable("index").orEmpty()}")
            return ExecutionResult.success(1)
        }
    }

    private class ParameterRecordingAction(private val seen: MutableList<String>) : WorkflowAction {
        override fun getIdentifier() = "record-parameter"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            seen.add(parameters.node("value").string.orEmpty())
            return ExecutionResult.success(1)
        }
    }

    private class SleepingAction(private val seen: MutableList<String>) : WorkflowAction {
        override fun getIdentifier() = "sleep"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            Thread.sleep(SLEEP_MS)
            seen.add("slept")
            return ExecutionResult.success(1)
        }
    }

    private companion object {
        const val SLEEP_MS = 50L
    }
}
