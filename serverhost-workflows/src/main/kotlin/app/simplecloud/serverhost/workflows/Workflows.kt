package app.simplecloud.serverhost.workflows

import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.repository.WorkflowRepository
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode

/**
 * Main entry point for working with workflows.
 * Provides methods to load and execute workflows.
 *
 * @param workflowRepository The workflow files, looked up by [executeWorkflow] and [executeWorkflowIds]
 * @param actions The actions workflow steps can use
 * @param contextSections The sections every workflow execution gets in its context, by top-level key, such as the
 * network secrets under `secrets`. They are added before the per-execution context initializer runs.
 */
class Workflows(
    private val workflowRepository: WorkflowRepository,
    actions: List<WorkflowAction> = emptyList(),
    private val contextSections: Map<String, ContextSectionSource> = emptyMap(),
) {

    private val logger = LogManager.getLogger(Workflows::class.java)
    private val workflowExecutor = WorkflowExecutor(actions)

    /** Loads all workflows from the repository and starts watching their files for changes. */
    fun loadAndWatchWorkflows() {
        logger.info("Loading workflows")
        workflowRepository.loadAndWatch()
    }

    /**
     * Executes a workflow by its id.
     * @param id The id of the workflow to execute
     * @param runtimeConfig The runtime configuration to use during execution
     * @param contextInitializer A function that initializes the workflow context
     * @return The execution result, containing both the context and the result, or null if the workflow was not found
     */
    fun executeWorkflow(
        id: String,
        runtimeConfig: ConfigurationNode = BasicConfigurationNode.root(),
        contextInitializer: (context: WorkflowContext) -> Unit = {},
    ): WorkflowExecutionResult? {
        val workflow = workflowRepository.findById(id)

        if (workflow == null) {
            logger.error("Workflow not found: $id")
            return null
        }

        return executeWorkflow(workflow, runtimeConfig, contextInitializer)
    }

    /**
     * Executes a workflow.
     * @param workflow The workflow configuration to execute
     * @param runtimeConfig The runtime configuration to use during execution
     * @param contextInitializer A function that initializes the workflow context
     * @return The execution result, containing both the context and the result
     */
    fun executeWorkflow(
        workflow: WorkflowConfig,
        runtimeConfig: ConfigurationNode = BasicConfigurationNode.root(),
        contextInitializer: (context: WorkflowContext) -> Unit = {},
    ): WorkflowExecutionResult {
        return workflowExecutor.executeWorkflow(workflow, runtimeConfig) { context ->
            addContextSections(context)
            contextInitializer(context)
        }
    }

    /**
     * Executes the workflows with [workflowIds] one after another, in order.
     * @param workflowIds The ids of the workflows to execute
     * @param runtimeConfig The runtime configuration to use during execution
     * @param contextInitializer A function that initializes the workflow context
     * @return The execution results in the order of [workflowIds], null for an id no workflow has
     */
    fun executeWorkflowIds(
        workflowIds: List<String>,
        runtimeConfig: ConfigurationNode = BasicConfigurationNode.root(),
        contextInitializer: (context: WorkflowContext) -> Unit = {},
    ): List<WorkflowExecutionResult?> {
        logger.info("Executing workflows in order: {}", workflowIds)
        return workflowIds.map { id -> executeWorkflow(id, runtimeConfig, contextInitializer) }
    }

    /** Cancels async steps that haven't started; running ones finish. See [WorkflowExecutor.close]. */
    fun close() {
        workflowExecutor.close()
    }

    private fun addContextSections(context: WorkflowContext) {
        for ((key, source) in contextSections) {
            addContextSection(context, key, source)
        }
    }

    @Suppress("TooGenericExceptionCaught") // a section that can't be read is left out; see ContextSectionSource
    private fun addContextSection(context: WorkflowContext, key: String, source: ContextSectionSource) {
        try {
            context.setContextSection(key, source.read())
        } catch (e: Exception) {
            logger.error("Could not read the context section '{}'; the workflow runs without it", key, e)
        }
    }
}
