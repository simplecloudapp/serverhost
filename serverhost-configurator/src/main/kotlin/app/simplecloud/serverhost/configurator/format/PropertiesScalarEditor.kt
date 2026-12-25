package app.simplecloud.serverhost.configurator.format

internal object PropertiesScalarEditor {

    fun render(
        content: String,
        values: Map<List<String>, String>,
    ): String? = values.entries.fold(content) { rendered, (path, value) ->
        renderValue(rendered, path, value) ?: return null
    }

    /** Replaces the value of the single line that sets the key of [path], or returns null if there is no such line. */
    private fun renderValue(content: String, path: List<String>, value: String): String? {
        require(path.size == 1) { "Properties bindings must identify exactly one key" }
        val key = path.single()
        val pattern = Regex(
            "(?m)^([ \\t\\f]*${Regex.escape(key)}[ \\t\\f]*(?:[=:][ \\t\\f]*|[ \\t\\f]+))([^\\r\\n]*)$",
        )
        val matches = pattern.findAll(content).toList()
        if (matches.size != 1 || hasContinuation(matches.single().groupValues[2])) {
            return null
        }
        val valueRange = requireNotNull(matches.single().groups[2]).range
        return content.replaceRange(valueRange, escapeValue(value))
    }

    private fun hasContinuation(value: String): Boolean =
        value.takeLastWhile { character -> character == '\\' }.length % 2 == 1

    private fun escapeValue(value: String): String = buildString(value.length) {
        value.forEachIndexed { index, character ->
            when (character) {
                '\\' -> append("\\\\")
                ' ' if index == 0 -> append("\\ ")
                '\t' -> append("\\t")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\u000c' -> append("\\f")
                else -> append(character)
            }
        }
    }
}
