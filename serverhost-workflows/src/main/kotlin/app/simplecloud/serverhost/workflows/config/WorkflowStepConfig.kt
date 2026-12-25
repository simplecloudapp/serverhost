package app.simplecloud.serverhost.workflows.config

import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.objectmapping.ConfigSerializable

/**
 * A step as users write it in a workflow file, also nested in a `simplecloud/foreach` step: which action it [uses],
 * when it runs (`if`), whether it runs in the background ([async]) and the parameters of the action (`with`). Users'
 * existing files are read into it, so its property names must keep matching their keys.
 */
@ConfigSerializable
data class WorkflowStepConfig(
    val name: String = "",
    val uses: String = "",
    val `if`: String? = null,
    val async: Boolean = false,
    val with: ConfigurationNode = BasicConfigurationNode.root(),
) {

    fun ifCondition(): String? = `if`
}
