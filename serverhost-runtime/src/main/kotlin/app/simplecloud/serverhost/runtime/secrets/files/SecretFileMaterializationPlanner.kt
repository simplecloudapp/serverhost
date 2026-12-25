package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.runtime.secrets.Sha256
import app.simplecloud.serverhost.runtime.secrets.files.SecretTemplateRestorer.RestoredTemplate
import java.nio.file.Path

/**
 * Decides what the materializer writes into one file and what the manifest then records about it. It is a pure
 * function of a [SecretFileSnapshot], the bindings configurators recorded for the file and the values, so that the
 * materializer does all the reading and writing.
 *
 * It first turns the current content back into its template ([SecretTemplateRestorer]). Then it resolves the
 * placeholders as text where that preserves the expected values. Typed placeholders and values that need escaping
 * are written through the parsed configuration instead ([SecretPlaceholderSubstitution]).
 */
internal object SecretFileMaterializationPlanner {

    fun plan(
        snapshot: SecretFileSnapshot,
        configuredBindings: List<SecretValueBinding>,
        values: SecretExpressionValues,
    ): SecretMaterializationPlan {
        val newRecord = SecretFileRecord()
        val template =
            SecretTemplateRestorer.restore(snapshot.content, snapshot.records, snapshot.manifestRecord ?: newRecord)
        requireReconcilableExactOccurrences(template, snapshot.relativePath)
        val bindings = SecretValueBindingMerger.merge(snapshot, template, configuredBindings, values)
        val materialization = materialize(snapshot, template.content, bindings, values)
        val record = recordMaterialization(template.baseRecord, materialization, configuredBindings)

        return SecretMaterializationPlan(
            serverDirectory = snapshot.serverDirectory,
            relativePath = snapshot.relativePath,
            file = snapshot.file,
            currentContent = snapshot.content,
            materializedContent = materialization.content,
            substitutions = materialization.substitutions,
            record = record,
            recordBeforeWrite = recordWithBindingMetadata(template.recordOfContent),
            retainWhenUnresolved = snapshot.records.isNotEmpty(),
        )
    }

    private fun requireReconcilableExactOccurrences(template: RestoredTemplate, relativePath: Path) {
        val baseRecord = template.baseRecord
        val exactOccurrencesLost = !template.restoredExactly &&
            baseRecord.exactOccurrences.isNotEmpty() &&
            !baseRecord.exactOccurrencesSemanticallyBound
        require(!exactOccurrencesLost) {
            "Secret-managed file changed and its previous secret locations cannot be reconciled safely: $relativePath"
        }
    }

    private fun materialize(
        snapshot: SecretFileSnapshot,
        templateContent: String,
        bindings: List<SecretValueBinding>,
        values: SecretExpressionValues,
    ): Materialization {
        val text = SecretPlaceholderSubstitution.substituteText(templateContent, snapshot.relativePath, values)
        val checked = SecretPlaceholderSubstitution.checkSubstitution(snapshot, text, templateContent, bindings, values)
        return when (checked) {
            CheckedSubstitution.Text -> textMaterialization(text, bindings, textMatchesBindings = true)

            is CheckedSubstitution.Rendered -> semanticMaterialization(checked, bindings, values)

            CheckedSubstitution.Unresolved -> {
                require(text.content == snapshot.content || text.content == templateContent) {
                    "Secret placeholders cannot be applied safely in structured file: ${snapshot.relativePath}"
                }
                textMaterialization(text, bindings, textMatchesBindings = false)
            }
        }
    }

    private fun textMaterialization(
        text: MaterializedSecretText,
        bindings: List<SecretValueBinding>,
        textMatchesBindings: Boolean,
    ): Materialization = Materialization(
        content = text.content,
        substitutions = text.substitutions,
        occurrences = text.occurrences,
        bindings = bindings,
        occurrencesSemanticallyBound = text.occurrences.isNotEmpty() && bindings.isNotEmpty() && textMatchesBindings,
    )

    private fun semanticMaterialization(
        semantic: CheckedSubstitution.Rendered,
        bindings: List<SecretValueBinding>,
        values: SecretExpressionValues,
    ): Materialization {
        val refreshedBindings = bindings.map { binding ->
            refreshMaterializedBinding(binding, semantic.materializedLocations, values)
        }
        return Materialization(
            content = semantic.content,
            substitutions = semantic.substitutions,
            occurrences = emptyList(),
            bindings = refreshedBindings,
            occurrencesSemanticallyBound = false,
        )
    }

    private fun refreshMaterializedBinding(
        binding: SecretValueBinding,
        materializedLocations: Set<Pair<ConfiguratorType, List<String>>>,
        values: SecretExpressionValues,
    ): SecretValueBinding {
        val materialized = binding.location in materializedLocations
        return when {
            materialized -> binding.copy(
                materializedValueSha256 = Sha256.hex(SecretExpressions.resolve(binding.templateValue, values)),
                secretKeys = SecretExpressions.keys(binding.templateValue),
            )

            else -> binding
        }
    }

    // A file with substitutions or configured bindings gets a new record; otherwise the base record stays, with the
    // merged bindings.
    private fun recordMaterialization(
        baseRecord: SecretFileRecord,
        materialization: Materialization,
        configuredBindings: List<SecretValueBinding>,
    ): SecretFileRecord {
        val hasNewLayout = materialization.substitutions > 0 || configuredBindings.isNotEmpty()
        return when {
            hasNewLayout -> SecretFileRecord(
                materializedContentSha256 = Sha256.hex(materialization.content),
                exactOccurrences = materialization.occurrences,
                exactOccurrencesSemanticallyBound = materialization.occurrencesSemanticallyBound,
                valueBindings = materialization.bindings,
            )

            else -> baseRecord.copy(valueBindings = materialization.bindings)
        }
    }

    // The record of the current content, kept while the new content is written, if it locates anything.
    private fun recordWithBindingMetadata(recordOfContent: SecretFileRecord?): SecretFileRecord? {
        val hasBindingMetadata = recordOfContent != null && recordOfContent.hasBindingMetadata()
        return when {
            hasBindingMetadata -> recordOfContent
            else -> null
        }
    }

    private data class Materialization(
        val content: String,
        val substitutions: Int,
        val occurrences: List<SecretExactOccurrence>,
        val bindings: List<SecretValueBinding>,
        val occurrencesSemanticallyBound: Boolean,
    )
}
