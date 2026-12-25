package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.runtime.secrets.Sha256

/** Accepts explicit editor changes without relaxing reconciliation of server-written files. */
internal object SecretFileEditorReplacement {

    /**
     * The record for [content] saved in the editor over a file that [record] described, or null if the content no
     * longer identifies every secret of [record] by its placeholder.
     */
    fun resolve(content: String, record: SecretFileRecord): SecretFileRecord? {
        val exactOccurrencesUnbound = record.exactOccurrences.isNotEmpty() && !record.exactOccurrencesSemanticallyBound
        val placeholderCounts = SecretExpressions.countReferences(content)
        if (exactOccurrencesUnbound || placeholderCounts.isEmpty()) return null

        val savedBindings = findSavedBindings(content, record.valueBindings) ?: return null
        val updatedRecord = record.copy(valueBindings = savedBindings)
        val placeholdersCoverRecord = SecretFileReconciler.placeholdersCoverRecord(
            content,
            placeholderCounts,
            updatedRecord,
        )
        return when {
            placeholdersCoverRecord -> SecretFileRecord(Sha256.hex(content), valueBindings = savedBindings)
            else -> null
        }
    }

    // The bindings with the templates the editor saved at their paths, or null if one of them is gone or holds other
    // placeholders than before.
    private fun findSavedBindings(content: String, bindings: List<SecretValueBinding>): List<SecretValueBinding>? {
        val valuesByType = readValuesByType(content, bindings)
        val savedBindings = bindings.mapNotNull { binding -> findSavedBinding(valuesByType, binding) }
        return when {
            savedBindings.size == bindings.size -> savedBindings
            else -> null
        }
    }

    private fun findSavedBinding(
        valuesByType: Map<ConfiguratorType, Map<List<String>, String>?>,
        binding: SecretValueBinding,
    ): SecretValueBinding? {
        val savedTemplate = valuesByType[binding.type]?.get(binding.configurationPath) ?: return null
        val keepsPlaceholders =
            SecretExpressions.references(savedTemplate) == SecretExpressions.references(binding.templateValue)
        return when {
            keepsPlaceholders -> binding.copy(
                templateValue = savedTemplate,
                materializedValueSha256 = Sha256.hex(savedTemplate),
            )

            else -> null
        }
    }
}
