package app.simplecloud.serverhost.workflows.executor

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorkflowExecutorTest {

    private val testAction = CountingAction("test")
    private val failingAction = FailingAction()
    private val delayedAction = DelayedAction()
    private val workflowExecutor = WorkflowExecutor(listOf(testAction, failingAction, delayedAction))

    @AfterEach
    fun tearDown() {
        workflowExecutor.close()
    }

    @Test
    fun `a workflow with one step runs the step and succeeds`() {
        val workflowConfig = workflow(WorkflowStepConfig(name = "test-step", uses = "test"))

        val result = workflowExecutor.executeWorkflow(workflowConfig)

        assertTrue(result.result.success)
        assertEquals(1, testAction.executeCount.get())
    }

    @Test
    fun `a failing step fails the workflow with its message`() {
        val workflowConfig = workflow(WorkflowStepConfig(name = "failing-step", uses = "failing"))

        val result = workflowExecutor.executeWorkflow(workflowConfig)

        assertFalse(result.result.success)
        assertEquals("Step '1. failing-step' failed: Intentional failure", result.result.errorMessage)
        assertEquals(1, failingAction.executeCount.get())
    }

    // A required plugin's reason, such as "Invalid Spigot resource ID", is only in its step's result.
    @Test
    fun `logs a failing step's error with its completion`() {
        val workflowConfig = workflow(WorkflowStepConfig(name = "failing-step", uses = "failing"))
        val logger = LogManager.getLogger(WorkflowExecutor::class.java) as Logger
        val infos = InfoAppender()
        infos.start()
        logger.addAppender(infos)

        try {
            workflowExecutor.executeWorkflow(workflowConfig)
        } finally {
            logger.removeAppender(infos)
            infos.stop()
        }

        val completion = infos.messages.single { message -> message.startsWith("Step execution completed") }
        assertTrue(completion.startsWith("Step execution completed: failing-step, success: false, duration: "))
        assertTrue(completion.endsWith("ms, error: Intentional failure"), completion)
    }

    @Test
    fun `a step whose condition is true runs`() {
        val workflowConfig = workflow(conditionalStep())
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("condition").set(true)

        val result = workflowExecutor.executeWorkflow(workflowConfig, runtimeConfig)

        assertTrue(result.result.success)
        assertEquals(1, testAction.executeCount.get())
    }

    @Test
    fun `a step whose condition is false is skipped`() {
        val workflowConfig = workflow(conditionalStep())
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("condition").set(false)

        val result = workflowExecutor.executeWorkflow(workflowConfig, runtimeConfig)

        assertTrue(result.result.success)
        assertEquals(0, testAction.executeCount.get())
    }

    @Test
    fun `a default value inside a template is not read as or in a condition`() {
        val backupStep = WorkflowStepConfig(
            name = "backup",
            uses = "test",
            `if` = "{{ runtime.properties.backup || true }} == true",
        )
        val workflowConfig = workflow(backupStep)
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("properties", "other").set("value")

        workflowExecutor.executeWorkflow(workflowConfig, runtimeConfig)

        assertEquals(1, testAction.executeCount.get())
    }

    @Test
    fun `steps with the same name all run`() {
        val first = WorkflowStepConfig(name = "duplicate-step", uses = "test")
        val second = WorkflowStepConfig(name = "duplicate-step", uses = "test")

        val result = workflowExecutor.executeWorkflow(workflow(first, second))

        assertTrue(result.result.success)
        assertEquals(2, testAction.executeCount.get())
    }

    @Test
    fun `of two actions with the same identifier the later one runs`() {
        val first = CountingAction("shared")
        val later = CountingAction("shared")
        val executor = WorkflowExecutor(listOf(first, later))

        executor.executeWorkflow(workflow(WorkflowStepConfig(name = "step", uses = "shared")))

        assertEquals(0, first.executeCount.get())
        assertEquals(1, later.executeCount.get())
    }

    @Test
    fun `async steps run at the same time`() {
        val rendezvous = RendezvousAction(steps = 2)
        val executor = WorkflowExecutor(listOf(rendezvous))
        val first = WorkflowStepConfig(name = "first", uses = "rendezvous", async = true)
        val second = WorkflowStepConfig(name = "second", uses = "rendezvous", async = true)

        val result = executor.executeWorkflow(workflow(first, second))
        executor.close()

        assertTrue(result.result.success)
        assertEquals(2, rendezvous.stepsThatMetTheOthers.get())
    }

    @Test
    fun `the failure of an async step fails the workflow and the step durations add up`() {
        val successStep = delayedStep("async-success-step", delayMs = 500, fail = false)
        val failingStep = delayedStep("async-failing-step", delayMs = 1000, fail = true)

        val result = workflowExecutor.executeWorkflow(workflow(successStep, failingStep))

        assertFalse(result.result.success)
        assertEquals(2, delayedAction.executeCount.get())
        assertEquals(
            "Async step 'async-failing-step' failed: Intentional delayed failure",
            result.result.errorMessage,
        )
        assertTrue(
            result.result.executionDurationMs >= 1500,
            "Result duration was ${result.result.executionDurationMs} ms, expected the sum of both steps",
        )
    }

    @Test
    fun `an async step that throws an error does not stop later async steps`() {
        val executor = WorkflowExecutor(listOf(ErrorThrowingAction(), testAction))
        val throwingStep = WorkflowStepConfig(name = "throwing", uses = "error", async = true)
        val laterStep = WorkflowStepConfig(name = "later", uses = "test", async = true)

        executor.executeWorkflow(workflow(throwingStep))
        val later = executor.executeWorkflow(workflow(laterStep))

        assertEquals(1, testAction.executeCount.get())
        assertTrue(later.result.success)
        executor.close()
    }

    @Test
    fun `after close an async step does not run`() {
        val asyncStep = WorkflowStepConfig(name = "background", uses = "test", async = true)

        workflowExecutor.close()
        workflowExecutor.executeWorkflow(workflow(asyncStep))

        assertEquals(0, testAction.executeCount.get())
    }

    // The step fails with its own message, so the result shows that it ran to its end, not the placeholder.
    @Test
    fun `an async step that runs when the executor closes runs to its end`() {
        val heldAction = HeldAction()
        val executor = WorkflowExecutor(listOf(heldAction))
        val runningStep = WorkflowStepConfig(name = "running", uses = "held", async = true)

        val workflowRun = CompletableFuture.supplyAsync { executor.executeWorkflow(workflow(runningStep)) }
        val stepStarted = heldAction.started.await(5, TimeUnit.SECONDS)
        executor.close()
        heldAction.release.countDown()
        val result = workflowRun.get(5, TimeUnit.SECONDS)

        assertTrue(stepStarted)
        assertEquals("Async step 'running' failed: Ended after its release", result.result.errorMessage)
    }

    private fun workflow(vararg steps: WorkflowStepConfig) = WorkflowConfig(name = "workflow", steps = steps.toList())

    private fun conditionalStep() = WorkflowStepConfig(
        name = "conditional-step",
        uses = "test",
        `if` = "{{ runtime.condition }}",
    )

    private fun delayedStep(name: String, delayMs: Long, fail: Boolean) = WorkflowStepConfig(
        name = name,
        uses = "delayed",
        async = true,
        with = BasicConfigurationNode.root().apply {
            node("delay").set(delayMs)
            node("fail").set(fail)
        },
    )

    /** Counts how often it runs; async steps run it on other threads. */
    class CountingAction(private val identifier: String) : WorkflowAction {
        val executeCount = AtomicInteger()

        override fun getIdentifier(): String = identifier

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            executeCount.incrementAndGet()
            return ExecutionResult.success()
        }
    }

    /** An action that always fails. */
    class FailingAction : WorkflowAction {
        val executeCount = AtomicInteger()

        override fun getIdentifier(): String = "failing"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            executeCount.incrementAndGet()
            return ExecutionResult.failure("Intentional failure")
        }
    }

    /** An action that sleeps for its `delay` parameter and then fails if its `fail` parameter is true. */
    class DelayedAction : WorkflowAction {
        val executeCount = AtomicInteger()

        override fun getIdentifier(): String = "delayed"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            executeCount.incrementAndGet()
            Thread.sleep(parameters.node("delay").long)
            return when {
                parameters.node("fail").boolean -> ExecutionResult.failure("Intentional delayed failure")
                else -> ExecutionResult.success()
            }
        }
    }

    /** Waits until [steps] steps run it at the same time, for at most 5 seconds. */
    class RendezvousAction(steps: Int) : WorkflowAction {
        private val running = CountDownLatch(steps)
        val stepsThatMetTheOthers = AtomicInteger()

        override fun getIdentifier(): String = "rendezvous"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            running.countDown()
            val metTheOthers = running.await(5, TimeUnit.SECONDS)
            if (metTheOthers) {
                stepsThatMetTheOthers.incrementAndGet()
            }
            return ExecutionResult.success()
        }
    }

    /** Signals [started] when it runs, then waits for [release] and fails with its own message. */
    class HeldAction : WorkflowAction {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        override fun getIdentifier(): String = "held"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult {
            started.countDown()
            release.await(5, TimeUnit.SECONDS)
            return ExecutionResult.failure("Ended after its release")
        }
    }

    /** An action that throws an [Error], which the executor does not catch. */
    class ErrorThrowingAction : WorkflowAction {
        override fun getIdentifier(): String = "error"

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult = throw AssertionError("an error, not an exception")
    }

    private class InfoAppender : AbstractAppender("infos", null, null, true, Property.EMPTY_ARRAY) {
        val messages = CopyOnWriteArrayList<String>()

        override fun append(event: LogEvent) {
            if (event.level == Level.INFO) {
                messages += event.message.formattedMessage
            }
        }
    }
}
