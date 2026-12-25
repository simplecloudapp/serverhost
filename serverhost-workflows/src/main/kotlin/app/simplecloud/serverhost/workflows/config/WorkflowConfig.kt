package app.simplecloud.serverhost.workflows.config

import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.objectmapping.ConfigSerializable

/**
 * A workflow as users write it in a workflow file: its name, its variables (available as `{{ vars.<name> }}`) and its
 * steps. Users' existing files are read into it, so its property names must keep matching their keys.
 */
@ConfigSerializable
data class WorkflowConfig(
    val name: String = "",
    val variables: ConfigurationNode = BasicConfigurationNode.root(),
    val steps: List<WorkflowStepConfig> = listOf(),
) {

    /** The names that more than one step has. */
    fun duplicateStepNames(): Set<String> {
        val stepNames = steps.map { step -> step.name }
        val countsByName = stepNames.groupingBy { name -> name }.eachCount()
        return countsByName.filterValues { count -> count > 1 }.keys
    }
}
