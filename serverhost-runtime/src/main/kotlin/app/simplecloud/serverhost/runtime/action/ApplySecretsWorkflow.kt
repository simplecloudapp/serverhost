package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.workflows.Workflows
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutionResult
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode

internal object ApplySecretsWorkflow {

    fun execute(
        workflows: Workflows,
        runtimeConfig: ConfigurationNode,
        contextInitializer: (context: WorkflowContext) -> Unit = {},
    ): WorkflowExecutionResult {
        val parameters = BasicConfigurationNode.root().also {
            it.node("dir").set("{{ runtime.server-dir }}")
        }
        val workflow = WorkflowConfig(
            name = "Apply server secrets",
            steps = listOf(
                WorkflowStepConfig(
                    name = "apply-secrets",
                    uses = ApplySecretsAction.IDENTIFIER,
                    with = parameters,
                ),
            ),
        )
        return workflows.executeWorkflow(workflow, runtimeConfig, contextInitializer)
    }
}
