package app.simplecloud.serverhost.workflows.executor

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.util.Conditions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode

private val logger = LogManager.getLogger(WorkflowExecutor::class.java)

/**
 * Executes workflows and their steps.
 *
 * @param actions The actions steps can use; when two share an identifier, the later one runs
 * @param asyncDispatcher Runs async steps
 */
class WorkflowExecutor(
    actions: List<WorkflowAction>,
    asyncDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val actionsByIdentifier = actions.associateBy { action -> action.getIdentifier() }

    // A supervisor job: an async step that fails with an Error, which runAction doesn't catch, must not cancel the
    // scope, or every async step launched after it would be cancelled before it runs. Such a step keeps the failure
    // that launchAsyncStep records for it.
    private val workflowScope = CoroutineScope(SupervisorJob() + asyncDispatcher)

    /**
     * Executes a workflow.
     *
     * Steps run in order; a failing step doesn't stop the remaining ones. After all steps, the executor waits for the
     * async steps and checks their results. The workflow fails with the last failure, and its duration is the sum of
     * the step durations up to that failure (all of them if every step succeeded).
     *
     * @param workflowConfig The workflow configuration to execute
     * @param runtimeConfig The runtime configuration to use during execution
     * @param contextInitializer A function that initializes the workflow context
     * @return The execution result, containing both the context and the result
     */
    fun executeWorkflow(
        workflowConfig: WorkflowConfig,
        runtimeConfig: ConfigurationNode = BasicConfigurationNode.root(),
        contextInitializer: (context: WorkflowContext) -> Unit = {},
    ): WorkflowExecutionResult {
        logger.info("Executing workflow: ${workflowConfig.name}")
        val duplicateStepNames = workflowConfig.duplicateStepNames()
        if (duplicateStepNames.isNotEmpty()) {
            logger.warn("Duplicate step names found in workflow '${workflowConfig.name}': $duplicateStepNames")
        }

        val startTimeMs = System.currentTimeMillis()
        val context = WorkflowContext(this, workflowConfig, runtimeConfig)
        contextInitializer(context)

        val stepOutcomes = buildList {
            for ((index, step) in workflowConfig.steps.withIndex()) {
                val stepName = "${index + 1}. ${step.name}"
                val stepCount = workflowConfig.steps.size
                logger.info(
                    "Executing step $stepName (${index + 1}/$stepCount), uses: ${step.uses}, async: ${step.async}",
                )
                add(StepOutcome("Step '$stepName'", startStep(step, context)))
            }
        }
        val asyncOutcomes = awaitAsyncSteps(workflowConfig, context)
        val overallResult = StepOutcome.combine(stepOutcomes + asyncOutcomes)

        val endTimeMs = System.currentTimeMillis()
        logger.info(
            "Workflow execution completed: ${workflowConfig.name}, success: ${overallResult.success}, " +
                "duration: ${endTimeMs - startTimeMs}ms",
        )
        return WorkflowExecutionResult(context, overallResult, startTimeMs, endTimeMs)
    }

    /**
     * Runs [step] the way a step of a workflow runs, except that it runs right away also when it is async, and its
     * result is only returned. For actions that run nested steps, such as `simplecloud/foreach`.
     */
    internal fun runStep(step: WorkflowStepConfig, context: WorkflowContext): ExecutionResult = when {
        isSkipped(step, context) -> skipStep(step)
        else -> runStepAction(step, context)
    }

    /**
     * Cancels the async steps whose jobs haven't started yet, and those launched after this call, so they fail without
     * running. A step whose job has started runs to its end: the actions don't stop for a cancellation. The runtime
     * calls it only when the runtime is cancelled, which nothing does yet: there is no shutdown hook.
     */
    fun close() {
        workflowScope.cancel()
    }

    /**
     * Runs [step], or launches it when it is async. The condition is evaluated first, also for an async step, so that
     * it sees the context as the steps before it left it, not as the steps after it change it while the job waits to
     * start. A skipped step launches no job. An async step returns a success for its launch; its result counts once the
     * async steps are done (see [launchAsyncStep]).
     */
    private fun startStep(step: WorkflowStepConfig, context: WorkflowContext): ExecutionResult = when {
        isSkipped(step, context) -> skipStep(step)
        step.async -> launchAsyncStep(step, context)
        else -> runStepAction(step, context)
    }

    // Runs the step's action without looking at its condition.
    private fun runStepAction(step: WorkflowStepConfig, context: WorkflowContext): ExecutionResult {
        val action = actionsByIdentifier[step.uses]
        return when (action) {
            null -> failWithoutAction(step)
            else -> runAction(step, action, context)
        }
    }

    /**
     * Launches [step], whose condition held, in a job and returns a success for the launch. A failure is recorded for
     * the step before the job starts, so the job's result always replaces it; a job that ends without a result,
     * because the step threw an Error or the job was cancelled before it ran, leaves the failure.
     */
    private fun launchAsyncStep(step: WorkflowStepConfig, context: WorkflowContext): ExecutionResult {
        logger.info("Launching async step: ${step.name}")

        val noResult = ExecutionResult.failure("The step ended without a result: it threw an Error or was cancelled")
        context.executionRecord.setAsyncStepResult(step.name, noResult)
        val job = workflowScope.launch { runAndRecordAsyncStep(step, context) }
        context.executionRecord.addAsyncJob(job)
        return ExecutionResult.success(0)
    }

    private fun runAndRecordAsyncStep(step: WorkflowStepConfig, context: WorkflowContext) {
        val result = runStepAction(step, context)
        context.executionRecord.setAsyncStepResult(step.name, result)
    }

    private fun isSkipped(step: WorkflowStepConfig, context: WorkflowContext): Boolean {
        val ifCondition = step.ifCondition() ?: return false
        return !Conditions.evaluate(ifCondition, context.getContextNode())
    }

    @Suppress("TooGenericExceptionCaught") // whatever an action throws fails its step, and the workflow goes on
    private fun runAction(step: WorkflowStepConfig, action: WorkflowAction, context: WorkflowContext): ExecutionResult {
        val startTimeMs = System.currentTimeMillis()
        return try {
            val result = action.execute(step, step.with, context)
            val durationMs = System.currentTimeMillis() - startTimeMs
            val resultWithDuration = result.withDurationIfUnset(durationMs)
            logger.info(describeStepCompletion(step, resultWithDuration, durationMs))
            resultWithDuration
        } catch (e: Exception) {
            logger.error("Error executing step: ${step.name}", e)
            val durationMs = System.currentTimeMillis() - startTimeMs
            ExecutionResult.failure("Exception during execution: ${e.message}", durationMs)
        }
    }

    /**
     * Waits for the async steps and returns their results, labelled for the workflow result. Async steps are looked
     * up by name, so a later async step with the same name hides their result. A skipped async step has none.
     */
    private fun awaitAsyncSteps(
        workflowConfig: WorkflowConfig,
        context: WorkflowContext,
    ): List<StepOutcome> {
        val asyncJobCount = context.executionRecord.asyncJobCount()
        if (asyncJobCount == 0) {
            return emptyList()
        }

        logger.info("Waiting for $asyncJobCount async jobs to complete")
        context.executionRecord.awaitAsyncJobs()
        logger.info("All async jobs completed")
        val asyncSteps = workflowConfig.steps.filter { step -> step.async }
        return buildList {
            for (step in asyncSteps) {
                val result = context.executionRecord.getAsyncStepResult(step.name)
                if (result != null) {
                    add(StepOutcome("Async step '${step.name}'", result))
                }
            }
        }
    }
}

// A failure names its error, which some actions only return and don't log.
private fun describeStepCompletion(step: WorkflowStepConfig, result: ExecutionResult, durationMs: Long): String {
    val summary = "Step execution completed: ${step.name}, success: ${result.success}, duration: ${durationMs}ms"
    return when {
        result.success -> summary
        else -> "$summary, error: ${result.errorMessage}"
    }
}

private fun skipStep(step: WorkflowStepConfig): ExecutionResult {
    logger.info("Skipping step ${step.name} because condition '${step.ifCondition()}' evaluated to false")
    return ExecutionResult.success(0)
}

private fun failWithoutAction(step: WorkflowStepConfig): ExecutionResult {
    logger.error("Action not found: ${step.uses}")
    return ExecutionResult.failure("Action not found: ${step.uses}")
}
