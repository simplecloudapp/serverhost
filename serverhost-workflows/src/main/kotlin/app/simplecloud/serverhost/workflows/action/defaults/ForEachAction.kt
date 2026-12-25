package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.util.ConfigurationPaths
import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import app.simplecloud.serverhost.workflows.util.StepParameters
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.serialize.SerializationException

/**
 * Iterates over an array and executes nested workflow steps for each item.
 *
 * Parameters:
 * - items: String - A template expression resolving to an array, e.g., "{{ runtime.tags }}"
 * - as: String - The variable name for the current item (accessible as {{ vars.<name> }})
 * - steps: List - The nested workflow steps to execute for each item. They are written like the steps of a workflow
 *   and run the same way, one after another: a nested step with `async: true` runs synchronously too.
 * - index-as: String (optional) - The variable name for the current index (0-based)
 * - fail-fast: Boolean = true - Whether to stop on the first error or continue all iterations
 */
class ForEachAction : WorkflowAction {
    private val logger = LogManager.getLogger(ForEachAction::class.java)

    override fun getIdentifier(): String = "simplecloud/foreach"

    override fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult {
        val startTimeMs = System.currentTimeMillis()

        return try {
            executeLoop(parameters, context, startTimeMs)
        } catch (e: SerializationException) {
            logger.error("Error reading the nested steps of a ForEach action", e)
            ExecutionResult.failure(
                "ForEach execution error: ${e.message}",
                System.currentTimeMillis() - startTimeMs,
            )
        }
    }

    private fun executeLoop(
        parameters: ConfigurationNode,
        context: WorkflowContext,
        startTimeMs: Long,
    ): ExecutionResult {
        val stepParameters = StepParameters(parameters, context.getContextNode())
        // Not translated: the template of the items expression names the path of the array, which is read as a list.
        val itemsExpression = parameters.node("items").string
            ?: return ExecutionResult.failure("Missing required parameter: items")
        val variableName = stepParameters.string("as")
            ?: return ExecutionResult.failure("Missing required parameter: as")
        val indexVariableName = stepParameters.string("index-as")
        val loopVariables = LoopVariables(variableName, indexVariableName)
        val failFast = stepParameters.boolean("fail-fast", true)
        // The nested steps are not translated here: each action translates its parameters when it runs, after the loop
        // variables of its iteration are set.
        val stepsNode = parameters.node("steps")
        if (!stepsNode.isList || stepsNode.childrenList().isEmpty()) {
            return ExecutionResult.failure("Missing or empty required parameter: steps")
        }

        val items = resolveItems(itemsExpression, context)
        if (items.isEmpty()) {
            logger.info("ForEach: items array is empty, skipping iteration")
            return ExecutionResult.success(System.currentTimeMillis() - startTimeMs)
        }

        logger.info("ForEach: iterating over ${items.size} items with variable '$variableName'")
        val nestedSteps = stepsNode.getList(WorkflowStepConfig::class.java).orEmpty()
        val results = runIterations(items, nestedSteps, loopVariables, failFast, context)
        return combineResults(results, failFast)
    }

    /** Runs [nestedSteps] for each item in order; with [failFast], no step runs after the first failure. */
    private fun runIterations(
        items: List<String>,
        nestedSteps: List<WorkflowStepConfig>,
        loopVariables: LoopVariables,
        failFast: Boolean,
        context: WorkflowContext,
    ): List<ExecutionResult> = buildList {
        iterations@ for ((index, item) in items.withIndex()) {
            logger.info("ForEach iteration ${index + 1}/${items.size}: ${loopVariables.item} = $item")
            setLoopVariables(loopVariables, index, item, context)
            for (nestedStep in nestedSteps) {
                val result = runNestedStep(nestedStep, context)
                add(result)
                val stopsLoop = failFast && !result.success
                if (stopsLoop) {
                    break@iterations
                }
            }
        }
    }

    private fun setLoopVariables(loopVariables: LoopVariables, index: Int, item: String, context: WorkflowContext) {
        context.setVariable(loopVariables.item, item)
        if (loopVariables.index != null) {
            context.setVariable(loopVariables.index, index.toString())
        }
    }

    private fun combineResults(results: List<ExecutionResult>, failFast: Boolean): ExecutionResult {
        val totalDurationMs = results.sumOf { result -> result.executionDurationMs }
        val failures = results.filter { result -> !result.success }
        val errors = failures.mapNotNull { failure -> failure.errorMessage }
        return when {
            errors.isEmpty() -> ExecutionResult.success(totalDurationMs)

            failFast -> ExecutionResult.failure(errors.first(), totalDurationMs)

            else -> ExecutionResult.failure(
                "ForEach completed with ${errors.size} errors: ${errors.first()}",
                totalDurationMs,
            )
        }
    }

    /**
     * Runs a nested step through the workflow executor, named after translating its name (to resolve, for example,
     * `{{ vars.tag }}`); a failure gets a message naming the step.
     */
    private fun runNestedStep(nestedStep: WorkflowStepConfig, context: WorkflowContext): ExecutionResult {
        val translatedStepName = ConfigurationUtils.translateString(nestedStep.name, context.getContextNode())
        val namedStep = nestedStep.copy(name = translatedStepName)
        val result = context.workflowExecutor.runStep(namedStep, context)
        if (result.success) {
            return result
        }
        val errorMsg = "ForEach step '$translatedStepName' failed: ${result.errorMessage}"
        logger.error(errorMsg)
        return ExecutionResult.failure(errorMsg, result.executionDurationMs)
    }

    private fun resolveItems(itemsExpression: String, context: WorkflowContext): List<String> {
        val path = ConfigurationUtils.firstTemplateExpression(itemsExpression)
        if (path == null) {
            logger.warn("ForEach: items expression '$itemsExpression' is not a valid template")
            return emptyList()
        }

        val itemsNode = ConfigurationPaths.nodeAt(context.getContextNode(), path)
        return when {
            itemsNode.isNull -> {
                logger.warn("ForEach: path '$path' resolved to null")
                emptyList()
            }

            itemsNode.isList -> itemsNode.childrenList().mapNotNull { item -> item.raw()?.toString() }

            else -> rawListItems(itemsNode)
        }
    }

    private fun rawListItems(itemsNode: ConfigurationNode): List<String> {
        val rawItems = itemsNode.raw() as? List<*>
        if (rawItems == null) {
            logger.warn("ForEach: items did not resolve to an array, got: ${itemsNode.raw()}")
            return emptyList()
        }
        return rawItems.filterNotNull().map { item -> item.toString() }
    }

    /** The names of the variables a loop sets for each item: the item itself and, if wanted, its index. */
    private data class LoopVariables(val item: String, val index: String?)
}
