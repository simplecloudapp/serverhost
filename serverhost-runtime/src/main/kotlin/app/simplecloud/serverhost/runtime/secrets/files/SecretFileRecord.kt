package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType

/**
 * Where the secret values in one materialized file are, so that the file browser can show the file with placeholders
 * instead of values, and the next materialization can find the placeholders again. It never holds a value, only
 * SHA-256 fingerprints of values.
 */
internal data class SecretFileRecord(
    /** The fingerprint of the whole file as the materializer wrote it. */
    val materializedContentSha256: String? = null,
    /** The text ranges that values replaced placeholders in, valid while the file's content is unchanged. */
    val exactOccurrences: List<SecretExactOccurrence> = emptyList(),
    /**
     * Whether the [valueBindings] hold the same placeholders as the [exactOccurrences]. Then a file whose text changed,
     * for example because a server rewrote its config with other formatting, can still be reconciled through the
     * values at the bindings' configuration paths. Without it, exact occurrences only fit the content they were
     * recorded for.
     */
    val exactOccurrencesSemanticallyBound: Boolean = false,
    /** The configuration values with placeholders, located by their path in the parsed file. */
    val valueBindings: List<SecretValueBinding> = emptyList(),
) {

    fun hasBindingMetadata(): Boolean =
        materializedContentSha256 != null ||
            exactOccurrences.isNotEmpty() ||
            exactOccurrencesSemanticallyBound ||
            valueBindings.isNotEmpty()

    /** Whether every value binding's template is the value at its configuration path in [content]. */
    fun hasMatchingValueTemplates(content: String): Boolean {
        val valuesByType = readValuesByType(content, valueBindings)
        return valueBindings.all { binding -> holdsTemplateValue(binding, valuesByType) }
    }

    private fun holdsTemplateValue(
        binding: SecretValueBinding,
        valuesByType: Map<ConfiguratorType, Map<List<String>, String>?>,
    ): Boolean {
        val values = valuesByType[binding.type]
        return values != null && values[binding.configurationPath] == binding.templateValue
    }
}
