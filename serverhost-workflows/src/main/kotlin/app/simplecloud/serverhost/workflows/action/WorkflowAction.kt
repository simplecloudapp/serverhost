package app.simplecloud.serverhost.workflows.action

import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import org.spongepowered.configurate.ConfigurationNode

/**
 * An action a workflow step runs, selected by the step's `uses`. The runtime passes its actions to
 * [app.simplecloud.serverhost.workflows.Workflows].
 */
interface WorkflowAction {
    /**
     * Gets the identifier for this action.
     * This should match the "uses" field in the workflow step configuration.
     * @return The action identifier
     */
    fun getIdentifier(): String

    /**
     * Executes the action with the given parameters and context.
     *
     * [parameters] is the step's `with` node as the workflow file has it, for a step of a workflow and a nested step
     * (of `simplecloud/foreach`) alike, so its templates are not resolved yet: each action resolves those of the
     * parameters it reads against `context.getContextNode()`, most of them through
     * [app.simplecloud.serverhost.workflows.util.StepParameters]. (`simplecloud/foreach` reads the template of its
     * `items` as the path of a list, and leaves the templates of its nested steps to their actions.) The context
     * holds the variables (see [WorkflowContext.setVariable]), the workflow store that later steps and workflows read
     * (see [WorkflowContext.withWorkflowStore]) and the values the runtime passes in (see [WorkflowContext.get]).
     * An async step may run at the same time as other steps of its workflow.
     *
     * The workflow executor sets the measured duration if the result has none, and turns an exception thrown here into
     * a failure of the step. It keeps an async step's result under the step's name until its async steps are done.
     *
     * @param stepConfig The step configuration
     * @param parameters The parameters for the action
     * @param context The workflow execution context
     * @return The result of the execution
     */
    fun execute(
        stepConfig: WorkflowStepConfig,
        parameters: ConfigurationNode,
        context: WorkflowContext,
    ): ExecutionResult
}
