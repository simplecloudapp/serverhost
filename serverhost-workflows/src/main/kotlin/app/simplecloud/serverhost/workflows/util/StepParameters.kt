package app.simplecloud.serverhost.workflows.util

import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.serialize.Scalars

/**
 * The [parameters] of a step (its `with` node), read with their templates translated against [contextNode]. It exists
 * so that an action translates every parameter it reads, the same way for a step of a workflow and a nested step of
 * `simplecloud/foreach`.
 */
class StepParameters(
    private val parameters: ConfigurationNode,
    private val contextNode: ConfigurationNode,
) {

    /** The parameter [key] as text with its templates translated, or null if it holds no scalar. */
    fun string(key: String): String? {
        val text = parameters.node(key).string ?: return null
        return ConfigurationUtils.translateString(text, contextNode)
    }

    /**
     * The parameter [key] as a boolean after translating its templates, read the way [ConfigurationNode.getBoolean]
     * reads one (`true`, `yes`, `1`, `false`, `no`, `0`, …), or [default] if it holds no scalar or doesn't read as a
     * boolean.
     */
    fun boolean(key: String, default: Boolean): Boolean {
        val text = string(key)
        return Scalars.BOOLEAN.tryDeserialize(text) ?: default
    }
}
