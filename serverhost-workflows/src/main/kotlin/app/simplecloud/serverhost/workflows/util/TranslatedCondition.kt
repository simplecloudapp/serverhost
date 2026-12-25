package app.simplecloud.serverhost.workflows.util

/**
 * Evaluates a condition whose variables [Conditions.evaluate] has already replaced: a comparison
 * of two values or a boolean value.
 */
internal object TranslatedCondition {

    /**
     * Evaluates simple, common patterns: `==` and `!=` compare text (quotes stripped), `>`, `<`, `>=` and `<=`
     * compare numbers, and `true` (any case) is true. Anything else is false.
     */
    fun evaluate(condition: String): Boolean = when {
        condition.contains("==") -> compareText(condition, "==") { left, right -> left == right }

        condition.contains("!=") -> compareText(condition, "!=") { left, right -> left != right }

        condition.contains(">") && !condition.contains(">=") ->
            compareNumbers(condition, ">") { left, right -> left > right }

        condition.contains("<") && !condition.contains("<=") ->
            compareNumbers(condition, "<") { left, right -> left < right }

        condition.contains(">=") -> compareNumbers(condition, ">=") { left, right -> left >= right }

        condition.contains("<=") -> compareNumbers(condition, "<=") { left, right -> left <= right }

        else -> condition.trim().equals("true", ignoreCase = true)
    }

    private fun compareText(condition: String, operator: String, comparison: (String, String) -> Boolean): Boolean {
        val parts = condition.split(operator, limit = 2)
        return comparison(ConfigurationUtils.stripQuotes(parts[0]), ConfigurationUtils.stripQuotes(parts[1]))
    }

    /**
     * Compares both sides as numbers; false if either side is not a number.
     */
    private fun compareNumbers(condition: String, operator: String, comparison: (Double, Double) -> Boolean): Boolean {
        val parts = condition.split(operator, limit = 2)
        val left = parts[0].trim().toDoubleOrNull()
        val right = parts[1].trim().toDoubleOrNull()
        return left != null && right != null && comparison(left, right)
    }
}
