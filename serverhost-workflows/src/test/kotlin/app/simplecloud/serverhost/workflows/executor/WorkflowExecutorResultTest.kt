package app.simplecloud.serverhost.workflows.executor

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.Test
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins how the executor combines step results into the workflow result.
 */
class WorkflowExecutorResultTest {

    private val seenVariables = CopyOnWriteArrayList<String>()
    private val executor = WorkflowExecutor(
        listOf(
            ResultAction(),
            ThrowingAction(),
            ErrorThrowingAction(),
            SleepingAction(),
            VariableReadingAction(seenVariables),
        ),
    )

    @Test
    fun `a successful workflow reports the sum of its step durations`() {
        val workflow = workflow(step("first", 10), step("second", 20), step("third", 30))

        val result = executor.executeWorkflow(workflow).result

        assertEquals(ExecutionResult.success(60), result)
    }

    @Test
    fun `the overall failure names the last failing step and the duration up to it`() {
        val workflow = workflow(
            step("first", 10),
            step("second", 20, failure = "A"),
            step("third", 30),
            step("fourth", 40, failure = "B"),
            step("fifth", 50),
        )

        val result = executor.executeWorkflow(workflow).result

        assertEquals(ExecutionResult.failure("Step '4. fourth' failed: B", 100), result)
    }

    @Test
    fun `async results are checked after all steps and add their durations`() {
        val workflow = workflow(
            step("sync", 5, failure = "S"),
            step("background", 7, failure = "A", async = true),
            step("after", 11),
        )

        val result = executor.executeWorkflow(workflow).result

        assertEquals(ExecutionResult.failure("Async step 'background' failed: A", 23), result)
    }

    // The sleeping step gives the async step time to record its result before the synchronous step of its name runs.
    @Test
    fun `a later synchronous step of the same name doesn't hide an async step's failure`() {
        val workflow = workflow(
            step("check", 7, failure = "A", async = true),
            WorkflowStepConfig(name = "wait", uses = "sleeping"),
            step("check", 3),
        )

        val result = executor.executeWorkflow(workflow).result

        assertEquals("Async step 'check' failed: A", result.errorMessage)
    }

    @Test
    fun `a successful async step adds its duration`() {
        val workflow = workflow(step("background", 7, async = true), step("sync", 3))

        val execution = executor.executeWorkflow(workflow)

        assertEquals(ExecutionResult.success(10), execution.result)
        assertEquals(ExecutionResult.success(7), execution.context.executionRecord.getAsyncStepResult("background"))
    }

    @Test
    fun `a missing action fails its step`() {
        val workflow = workflow(WorkflowStepConfig(name = "lost", uses = "missing"))

        val execution = executor.executeWorkflow(workflow)

        assertEquals("Step '1. lost' failed: Action not found: missing", execution.result.errorMessage)
    }

    @Test
    fun `a missing action of an async step fails it after the async steps`() {
        val workflow = workflow(
            WorkflowStepConfig(name = "lost", uses = "missing", async = true),
            step("background", 3, async = true),
        )

        val result = executor.executeWorkflow(workflow).result

        assertEquals("Async step 'lost' failed: Action not found: missing", result.errorMessage)
    }

    @Test
    fun `an exception thrown by an action fails the step`() {
        val workflow = workflow(WorkflowStepConfig(name = "explode", uses = "throwing"))

        val execution = executor.executeWorkflow(workflow)

        assertEquals("Step '1. explode' failed: Exception during execution: boom", execution.result.errorMessage)
    }

    @Test
    fun `an exception thrown by an async action fails the async step`() {
        val workflow = workflow(WorkflowStepConfig(name = "explode", uses = "throwing", async = true))

        val result = executor.executeWorkflow(workflow).result

        assertEquals("Async step 'explode' failed: Exception during execution: boom", result.errorMessage)
    }

    @Test
    fun `an Error thrown by an async action fails the async step`() {
        val workflow = workflow(WorkflowStepConfig(name = "crash", uses = "throwing-error", async = true))

        val result = executor.executeWorkflow(workflow).result

        assertEquals(
            "Async step 'crash' failed: The step ended without a result: it threw an Error or was cancelled",
            result.errorMessage,
        )
    }

    @Test
    fun `an async step launched after the executor is closed fails`() {
        val closedExecutor = WorkflowExecutor(listOf(ResultAction()))
        closedExecutor.close()
        val workflow = workflow(step("background", 5, async = true))

        val result = closedExecutor.executeWorkflow(workflow).result

        assertEquals(
            "Async step 'background' failed: The step ended without a result: it threw an Error or was cancelled",
            result.errorMessage,
        )
    }

    @Test
    fun `results without a duration get the measured duration`() {
        val workflow = workflow(
            WorkflowStepConfig(name = "sync", uses = "sleeping"),
            WorkflowStepConfig(name = "background", uses = "sleeping", async = true),
        )

        val execution = executor.executeWorkflow(workflow)

        val asyncDuration = execution.context.executionRecord.getAsyncStepResult("background")?.executionDurationMs ?: 0
        val syncDuration = execution.result.executionDurationMs - asyncDuration
        assertTrue(syncDuration >= SLEEP_MS, "sync duration was $syncDuration")
        assertTrue(asyncDuration >= SLEEP_MS, "async duration was $asyncDuration")
        assertTrue(execution.result.success)
    }

    @Test
    fun `a skipped step succeeds without running`() {
        val workflow = workflow(
            WorkflowStepConfig(name = "skipped", uses = "throwing", `if` = "{{ runtime.run }}"),
        )
        val runtime = BasicConfigurationNode.root().also { it.node("run").set(false) }

        val execution = executor.executeWorkflow(workflow, runtime)

        assertEquals(ExecutionResult.success(0), execution.result)
    }

    @Test
    fun `a skipped async step launches no job`() {
        val workflow = workflow(
            WorkflowStepConfig(name = "skipped", uses = "throwing", async = true, `if` = "{{ runtime.run }}"),
        )
        val runtime = BasicConfigurationNode.root().also { it.node("run").set(false) }

        val execution = executor.executeWorkflow(workflow, runtime)

        assertEquals(ExecutionResult.success(0), execution.result)
        assertEquals(0, execution.context.executionRecord.asyncJobCount())
    }

    // The job starts only after the next step changed the variable its condition reads.
    @Test
    fun `an async step's condition sees the context before the steps after it`() {
        val asyncStepsMayStart = CountDownLatch(1)
        val asyncThread = Executors.newSingleThreadExecutor()
        asyncThread.execute { asyncStepsMayStart.await() }
        val ranSteps = CopyOnWriteArrayList<String>()
        val gatedExecutor = WorkflowExecutor(
            listOf(RecordingAction(ranSteps), ClearingAction(asyncStepsMayStart)),
            asyncThread.asCoroutineDispatcher(),
        )
        val workflow = workflow(
            WorkflowStepConfig(name = "background", uses = "record", async = true, `if` = "{{ vars.run }}"),
            WorkflowStepConfig(name = "clear", uses = "clear-run"),
        )

        val execution = gatedExecutor.executeWorkflow(workflow) { context -> context.setVariable("run", "true") }
        asyncThread.shutdown()

        assertTrue(execution.result.success, execution.result.errorMessage)
        assertEquals(listOf("background"), ranSteps)
    }

    @Test
    fun `the context initializer runs before the first step`() {
        val workflow = workflow(WorkflowStepConfig(name = "read", uses = "read-variable"))

        executor.executeWorkflow(workflow) { context -> context.setVariable("greeting", "hello") }

        assertEquals(listOf("hello"), seenVariables)
    }

    private fun workflow(vararg steps: WorkflowStepConfig) = WorkflowConfig(name = "results", steps = steps.toList())

    private fun step(name: String, durationMs: Long, failure: String? = null, async: Boolean = false) =
        WorkflowStepConfig(
            name = name,
            uses = "result",
            async = async,
            with = BasicConfigurationNode.root().also { parameters ->
                parameters.node("duration").set(durationMs)
                parameters.node("failure").set(failure)
            },
        )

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

    private class ErrorThrowingAction : WorkflowAction {
        override fun getIdentifier() = "throwing-error"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult = throw StepError()
    }

    /** An Error, which the executor doesn't catch, unlike the exceptions an action throws. */
    private class StepError : Error("crashed")

    private class SleepingAction : WorkflowAction {
        override fun getIdentifier() = "sleeping"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            Thread.sleep(SLEEP_MS)
            return ExecutionResult.success()
        }
    }

    private class RecordingAction(private val ran: MutableList<String>) : WorkflowAction {
        override fun getIdentifier() = "record"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            ran.add(stepConfig.name)
            return ExecutionResult.success()
        }
    }

    // Sets the variable `run` to false, then lets the async steps start.
    private class ClearingAction(private val asyncStepsMayStart: CountDownLatch) : WorkflowAction {
        override fun getIdentifier() = "clear-run"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            context.setVariable("run", "false")
            asyncStepsMayStart.countDown()
            return ExecutionResult.success()
        }
    }

    private class VariableReadingAction(private val seen: MutableList<String>) : WorkflowAction {
        override fun getIdentifier() = "read-variable"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            seen.add(context.readVariable("greeting").orEmpty())
            return ExecutionResult.success()
        }
    }

    private companion object {
        const val SLEEP_MS = 20L
    }
}
