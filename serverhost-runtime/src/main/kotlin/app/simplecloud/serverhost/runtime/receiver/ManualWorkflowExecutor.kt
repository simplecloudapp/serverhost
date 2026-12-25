package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutionResult
import org.spongepowered.configurate.ConfigurationNode

/**
 * Runs a workflow by its ID for [ManualWorkflowRequestReceiver]. The runtime passes `Workflows::executeWorkflow`; it
 * exists so that tests can run the receiver without workflow files. Returns null if no workflow has the ID.
 */
fun interface ManualWorkflowExecutor {
    fun execute(
        workflowId: String,
        runtimeConfig: ConfigurationNode,
        contextInitializer: (context: WorkflowContext) -> Unit,
    ): WorkflowExecutionResult?
}
