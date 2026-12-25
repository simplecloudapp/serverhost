package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.workflows.util.ConfigurationUtils
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import com.google.gson.reflect.TypeToken
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode

internal object RuntimeArgumentResolver {

    /**
     * Splits [value], a JSON array of strings or plain arguments separated by whitespace, into arguments and resolves
     * their `{{ runtime.… }}` placeholders against [deploymentInformation].
     */
    fun resolve(value: String?, deploymentInformation: ConfigurationNode): List<String> {
        if (value.isNullOrBlank()) return emptyList()

        val contextNode = BasicConfigurationNode.root()
        contextNode.node("runtime").set(deploymentInformation)

        val isJsonArray = value.startsWith("[") && value.endsWith("]")
        val arguments = when {
            isJsonArray -> parseJsonArrayOrSplit(value)
            else -> splitPlainArguments(value)
        }
        return arguments.map { argument -> ConfigurationUtils.translateString(argument, contextNode) }
    }

    // A value that only looks like a JSON array is split as plain arguments.
    private fun parseJsonArrayOrSplit(value: String): List<String> = try {
        val listType = object : TypeToken<List<String>>() {}.type
        Gson().fromJson<List<String>>(value, listType) ?: emptyList()
    } catch (ignored: JsonSyntaxException) {
        splitPlainArguments(value)
    }

    /**
     * Splits [value] at whitespace ([Char.isWhitespace]) outside `{{ }}` placeholders. A placeholder may contain
     * whitespace and runs to the first `}}`, or to the end when it is never closed.
     */
    internal fun splitPlainArguments(value: String): List<String> =
        generateSequence(nextArgument(value, 0)) { previous -> nextArgument(value, previous.last + 1) }
            .map { argument -> value.substring(argument) }
            .toList()

    /**
     * The index range of the first argument at or after [from], or `null` when only whitespace is left.
     */
    private fun nextArgument(value: String, from: Int): IntRange? {
        val start = skipWhitespace(value, from)
        return when (start) {
            value.length -> null
            else -> start until argumentEnd(value, start)
        }
    }

    private tailrec fun skipWhitespace(value: String, index: Int): Int = when {
        index < value.length && value[index].isWhitespace() -> skipWhitespace(value, index + 1)
        else -> index
    }

    private tailrec fun argumentEnd(value: String, index: Int): Int = when {
        value.startsWith("{{", index) -> argumentEnd(value, placeholderEnd(value, index))
        index < value.length && !value[index].isWhitespace() -> argumentEnd(value, index + 1)
        else -> index
    }

    /**
     * The index after the placeholder that opens at [start].
     */
    private fun placeholderEnd(value: String, start: Int): Int {
        val close = value.indexOf("}}", start + 2)
        return when {
            close < 0 -> value.length
            else -> close + 2
        }
    }
}
