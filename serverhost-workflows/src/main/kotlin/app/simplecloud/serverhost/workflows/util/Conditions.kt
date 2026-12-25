package app.simplecloud.serverhost.workflows.util

import org.spongepowered.configurate.ConfigurationNode

/**
 * Evaluates the conditions of workflow steps (`if:`), such as `{{ runtime.persistent }} == false`.
 */
object Conditions {

    private val VALUE_WITH_DEFAULT_PATTERN = Regex("value\\(([^,]+),\\s*([^\\)]+)\\)")
    private val EXISTS_PATTERN = Regex("^exists\\((.+)\\)$")
    private val NOT_EXISTS_PATTERN = Regex("^!exists\\((.+)\\)$")

    /**
     * Evaluates a condition string that may contain variables.
     * Variables are replaced with their values from the configuration node before evaluation. `||` and `&&` combine
     * conditions only outside a template: inside one, `||` gives the template its default value, as in
     * [ConfigurationUtils.translateString].
     *
     * @param condition The condition string to evaluate
     * @param configNode The configuration node to get values from
     * @return The result of the condition evaluation
     */
    fun evaluate(condition: String, configNode: ConfigurationNode): Boolean {
        val conditionWithDefaults = resolveValueFunctions(condition, configNode)
        val trimmedCondition = conditionWithDefaults.trim()
        val alternatives = splitOutsideTemplates(trimmedCondition, "||")
        val requirements = splitOutsideTemplates(trimmedCondition, "&&")
        val existsMatch = EXISTS_PATTERN.matchEntire(trimmedCondition)
        val notExistsMatch = NOT_EXISTS_PATTERN.matchEntire(trimmedCondition)
        return when {
            alternatives.size > 1 -> alternatives.any { alternative -> evaluate(alternative, configNode) }
            requirements.size > 1 -> requirements.all { requirement -> evaluate(requirement, configNode) }
            existsMatch != null -> pathExists(existsMatch.groupValues[1], configNode)
            notExistsMatch != null -> !pathExists(notExistsMatch.groupValues[1], configNode)
            else -> TranslatedCondition.evaluate(ConfigurationUtils.translateString(conditionWithDefaults, configNode))
        }
    }

    /**
     * The parts of [condition] between the occurrences of [operator] that are not inside a template. Templates are
     * masked first, so the operator is only searched for in the text around them.
     */
    private fun splitOutsideTemplates(condition: String, operator: String): List<String> {
        val maskedCondition = ConfigurationUtils.TEMPLATE_PATTERN.replace(condition) { template ->
            " ".repeat(template.value.length)
        }
        val operatorPattern = Regex(Regex.escape(operator))
        val operatorMatches = operatorPattern.findAll(maskedCondition).toList()
        val operatorStarts = operatorMatches.map { match -> match.range.first }
        val operatorEnds = operatorMatches.map { match -> match.range.last + 1 }
        val partStarts = listOf(0) + operatorEnds
        val partEnds = operatorStarts + condition.length
        val partRanges = partStarts.zip(partEnds)
        return partRanges.map { (start, end) -> condition.substring(start, end) }
    }

    // A blank path names no node, so it doesn't exist.
    private fun pathExists(pathExpression: String, configNode: ConfigurationNode): Boolean {
        val normalizedPath = normalizePath(pathExpression)
        return when {
            normalizedPath.isBlank() -> false
            else -> !ConfigurationPaths.nodeAt(configNode, normalizedPath).isNull
        }
    }

    private fun normalizePath(pathExpression: String): String {
        val strippedPath = ConfigurationUtils.stripQuotes(pathExpression)
        return ConfigurationUtils.singleTemplateExpression(strippedPath) ?: strippedPath.trim()
    }

    private fun resolveValueFunctions(condition: String, configNode: ConfigurationNode): String =
        VALUE_WITH_DEFAULT_PATTERN.replace(condition) { match -> resolveValueFunction(match, configNode) }

    // `value(path, default)`: the value at the path, or the default if the path is blank or has no value.
    private fun resolveValueFunction(match: MatchResult, configNode: ConfigurationNode): String {
        val normalizedPath = normalizePath(match.groupValues[1])
        val defaultValueExpression = match.groupValues[2]
        val value = when {
            normalizedPath.isEmpty() -> null
            else -> ConfigurationPaths.valueAt(configNode, normalizedPath)
        }
        return value ?: resolveDefaultValue(defaultValueExpression, configNode)
    }

    private fun resolveDefaultValue(defaultValueExpression: String, configNode: ConfigurationNode): String {
        val strippedDefault = ConfigurationUtils.stripQuotes(defaultValueExpression)
        val defaultPath = ConfigurationUtils.singleTemplateExpression(strippedDefault)
        if (defaultPath.isNullOrBlank()) {
            return strippedDefault
        }

        return ConfigurationPaths.valueAt(configNode, defaultPath) ?: strippedDefault
    }
}
