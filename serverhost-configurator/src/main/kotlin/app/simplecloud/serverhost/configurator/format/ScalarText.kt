package app.simplecloud.serverhost.configurator.format

import java.util.Locale

/** Text scanning and replacements for scalar editors. */
internal object ScalarText {

    /** Splits [content] into lines. A line ends before `\n`; a `\r` at its end is not part of it. */
    fun lines(content: String): List<ScalarLine> {
        val texts = content.split('\n')
        val starts = texts.runningFold(0) { start, text -> start + text.length + 1 }
        return texts.zip(starts)
            .filter { (_, start) -> start < content.length }
            .map { (text, start) -> ScalarLine(start, text.removeSuffix("\r")) }
    }

    /** Index of the first [target] from [start] on that is not inside quotes, or -1. */
    fun indexOfUnquoted(value: String, target: Char, start: Int = 0): Int =
        indexOfUnquoted(value, target, start, QuoteState())

    private tailrec fun indexOfUnquoted(value: String, target: Char, index: Int, state: QuoteState): Int = when {
        index >= value.length -> -1
        !state.quoted && value[index] == target -> index
        else -> indexOfUnquoted(value, target, index + 1, state.next(value[index]))
    }

    /** First index from [start] on that is not whitespace, or the length of [value]. */
    fun skipWhitespace(value: String, start: Int): Int =
        (start until value.length).firstOrNull { index -> !value[index].isWhitespace() } ?: value.length

    /** Moves [end] back over the whitespace right before it. */
    fun trimWhitespaceBefore(value: String, end: Int): Int = value.substring(0, end).trimEnd().length

    fun applyReplacements(content: String, replacements: List<ScalarReplacement>): String =
        replacements.sortedByDescending(ScalarReplacement::start).fold(content) { rendered, replacement ->
            rendered.replaceRange(replacement.start, replacement.end, replacement.value)
        }

    /** Quotes [value] as a double-quoted string that YAML and TOML read the same way. */
    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\t' -> append("\\t")
                '\n' -> append("\\n")
                '\u000c' -> append("\\f")
                '\r' -> append("\\r")
                in '\u0000'..'\u001f', in '\u007f'..'\u009f' -> append("\\u%04x".format(Locale.ROOT, character.code))
                else -> append(character)
            }
        }
        append('"')
    }

    private data class QuoteState(
        val singleQuoted: Boolean = false,
        val doubleQuoted: Boolean = false,
        val escaped: Boolean = false,
    ) {
        val quoted: Boolean get() = singleQuoted || doubleQuoted

        fun next(character: Char): QuoteState = when {
            escaped -> copy(escaped = false)
            doubleQuoted && character == '\\' -> copy(escaped = true)
            !doubleQuoted && character == '\'' -> copy(singleQuoted = !singleQuoted)
            !singleQuoted && character == '"' -> copy(doubleQuoted = !doubleQuoted)
            else -> this
        }
    }
}
