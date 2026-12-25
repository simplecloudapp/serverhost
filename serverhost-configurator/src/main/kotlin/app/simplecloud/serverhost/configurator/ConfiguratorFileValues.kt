package app.simplecloud.serverhost.configurator

import java.nio.file.Path
import java.util.Locale

/**
 * Serves the apply-secrets step and the file browser's view of a secret-managed file: it finds the [ConfiguratorType]
 * of a file and puts values back into a config file, keeping the rest of the file as it is where the format allows it.
 */
object ConfiguratorFileValues {

    /** The type whose format has the file name extension of [file], or null if none has. */
    fun inferType(file: Path): ConfiguratorType? {
        val fileName = file.fileName?.toString().orEmpty()
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
        return ConfiguratorType.entries.firstOrNull { type -> extension in type.format.fileExtensions }
    }

    /**
     * [content] with the values at the paths of [values] replaced, without changing the source file. Replaced in the
     * text where the format can do that, so layout and comments stay, and serialized again otherwise. Null if
     * [content] can't be read, a path of [values] holds no value in it, or the result doesn't read back as [content]'s
     * values with [values] applied.
     */
    fun renderWithValues(
        content: String,
        type: ConfiguratorType,
        values: Map<List<String>, ScalarValue>,
    ): String? {
        val format = type.format
        val originalValues = format.readValues(content) ?: return null
        if (!originalValues.keys.containsAll(values.keys)) return null

        val expectedValues = originalValues + values.mapValues { (_, value) -> value.text }
        val sourcePreservingContent = format.renderPreservingSource(content, values)
        return when {
            sourcePreservingContent != null && format.readValues(sourcePreservingContent) == expectedValues ->
                sourcePreservingContent

            else -> reserializeChecked(content, type, values, expectedValues)
        }
    }

    private fun reserializeChecked(
        content: String,
        type: ConfiguratorType,
        values: Map<List<String>, ScalarValue>,
        expectedValues: Map<List<String>, String>,
    ): String? {
        val reserializedContent = type.format.reserialize(content, values)
        return when {
            reserializedContent != null && type.format.readValues(reserializedContent) == expectedValues ->
                reserializedContent

            else -> null
        }
    }
}
