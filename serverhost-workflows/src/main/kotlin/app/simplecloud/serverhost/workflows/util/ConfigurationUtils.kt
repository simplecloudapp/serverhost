package app.simplecloud.serverhost.workflows.util

import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode

/**
 * Translates templates such as `{{ runtime.name }}` in strings and configuration nodes.
 */
object ConfigurationUtils {

    // One template, e.g. `{{ runtime.name }}`; the group is the expression inside the braces.
    internal val TEMPLATE_PATTERN = Regex("\\{\\{\\s*([^}]+)\\s*\\}\\}")

    /**
     * Strips surrounding quotes (single or double) from a string.
     * Examples: 'value' -> value, "value" -> value, value -> value
     */
    internal fun stripQuotes(value: String): String {
        val trimmed = value.trim()
        return when {
            trimmed.startsWith("'") && trimmed.endsWith("'") && trimmed.length >= 2 ->
                trimmed.substring(1, trimmed.length - 1)

            trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2 ->
                trimmed.substring(1, trimmed.length - 1)

            else -> trimmed
        }
    }

    /**
     * Translates a string by replacing variables with their values from the configuration node.
     * Variables are in the format {{ path.to.value }}.
     *
     * @param input The input string containing variables
     * @param configNode The configuration node to get values from
     * @return The translated string with variables replaced by their values
     */
    fun translateString(input: String, configNode: ConfigurationNode): String {
        return TEMPLATE_PATTERN.replace(input) { matchResult ->
            val expression = matchResult.groupValues[1].trim()
            resolveTemplateExpression(expression, configNode) ?: matchResult.value
        }
    }

    private fun resolveTemplateExpression(expression: String, configNode: ConfigurationNode): String? {
        val defaultSeparatorIndex = expression.indexOf("||")
        if (defaultSeparatorIndex < 0) {
            return ConfigurationPaths.valueAt(configNode, expression)
        }

        val path = expression.substring(0, defaultSeparatorIndex).trim()
        val defaultExpression = expression.substring(defaultSeparatorIndex + 2).trim()
        return ConfigurationPaths.valueAt(configNode, path) ?: when {
            defaultExpression.isEmpty() -> null
            else -> stripQuotes(defaultExpression)
        }
    }

    /**
     * Translates all string values in a configuration node using another configuration node as context.
     * String values that contain variables in the format {{ path.to.value }} will be translated.
     *
     * @param sourceNode The source configuration node containing values to translate
     * @param contextNode The context configuration node to get values from
     * @return A new configuration node with all string values translated
     */
    fun translateNode(sourceNode: ConfigurationNode, contextNode: ConfigurationNode): ConfigurationNode {
        val resultNode = BasicConfigurationNode.root()
        translateInto(sourceNode, resultNode, contextNode)
        return resultNode
    }

    /**
     * Writes the translation of [sourceNode] into [targetNode], recursively for maps and lists.
     */
    private fun translateInto(
        sourceNode: ConfigurationNode,
        targetNode: ConfigurationNode,
        contextNode: ConfigurationNode,
    ) {
        when {
            sourceNode.isMap -> translateMap(sourceNode, targetNode, contextNode)
            sourceNode.isList -> translateList(sourceNode, targetNode, contextNode)
            else -> translateScalar(sourceNode, targetNode, contextNode)
        }
    }

    private fun translateMap(
        sourceNode: ConfigurationNode,
        targetNode: ConfigurationNode,
        contextNode: ConfigurationNode,
    ) {
        for ((key, childNode) in sourceNode.childrenMap()) {
            translateInto(childNode, targetNode.node(key), contextNode)
        }
    }

    private fun translateList(
        sourceNode: ConfigurationNode,
        targetNode: ConfigurationNode,
        contextNode: ConfigurationNode,
    ) {
        // An empty list stays a list.
        targetNode.set(emptyList<String>())
        for (childNode in sourceNode.childrenList()) {
            // The element of a map starts as an empty map, so an empty map keeps its place in the list.
            val element = targetNode.appendListNode()
            if (childNode.isMap) {
                element.set(emptyMap<String, String>())
            }
            translateInto(childNode, element, contextNode)
        }
    }

    // Translates text; a scalar that isn't text, such as a number or a boolean, is kept as it is.
    private fun translateScalar(
        sourceNode: ConfigurationNode,
        targetNode: ConfigurationNode,
        contextNode: ConfigurationNode,
    ) {
        val text = sourceNode.raw() as? String
        if (text == null) {
            targetNode.set(sourceNode.raw())
            return
        }
        targetNode.set(translateString(text, contextNode))
    }

    /**
     * The expression inside [text] if [text], apart from surrounding whitespace, is one template: `runtime.tags` for
     * `{{ runtime.tags }}`. Null otherwise.
     */
    fun singleTemplateExpression(text: String): String? {
        val match = TEMPLATE_PATTERN.matchEntire(text.trim()) ?: return null
        return match.groupValues[1].trim()
    }

    /** The expression inside the first template in [text], or null if [text] has none. */
    fun firstTemplateExpression(text: String): String? {
        val match = TEMPLATE_PATTERN.find(text) ?: return null
        return match.groupValues[1].trim()
    }
}
