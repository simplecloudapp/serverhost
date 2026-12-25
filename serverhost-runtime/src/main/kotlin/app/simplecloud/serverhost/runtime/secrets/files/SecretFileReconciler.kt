package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorFileValues
import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.configurator.ScalarValue
import app.simplecloud.serverhost.runtime.secrets.Sha256
import java.nio.file.Path

/** Reconciles managed secret identities without searching for their plaintext values. */
internal object SecretFileReconciler {

    fun resolve(file: Path, content: String): SecretFileEditorView {
        val records = findRecords(file)
        val anyRecordLocatesSecrets = records.any(SecretFileRecord::hasBindingMetadata)
        return when {
            records.isEmpty() -> unmanagedView()
            !anyRecordLocatesSecrets -> resolvePlaceholderTemplate(content) ?: managedUnresolvedView()
            else -> resolveLocatedSecrets(content, records)
        }
    }

    fun restoreExact(content: String, record: SecretFileRecord): String? {
        if (
            record.exactOccurrences.isEmpty() ||
            record.materializedContentSha256 != Sha256.hex(content)
        ) {
            return null
        }

        val occurrences = record.exactOccurrences.sortedBy(SecretExactOccurrence::start)
        val previousEnds = listOf(0) + occurrences.map(SecretExactOccurrence::end)
        val occurrencesMatch = occurrences.zip(previousEnds).all { (occurrence, previousEnd) ->
            occurrenceHoldsItsValue(content, occurrence, previousEnd)
        }
        if (!occurrencesMatch) return null

        val restored = StringBuilder(content)
        for (occurrence in occurrences.asReversed()) {
            restored.replace(occurrence.start, occurrence.end, occurrence.placeholder)
        }
        val restoredContent = restored.toString()
        return when {
            record.hasMatchingValueTemplates(restoredContent) -> restoredContent
            else -> null
        }
    }

    /** Restores every semantic binding that still contains its recorded materialized value. */
    fun restoreSemantic(content: String, record: SecretFileRecord): String? {
        val resolutions = resolveSemanticBindings(content, record)
        return restoreResolvedSemanticBindings(content, record, resolutions, requireAll = false)
    }

    fun placeholdersCoverRecord(
        content: String,
        placeholderCounts: Map<SecretExpressionReference, Int>,
        record: SecretFileRecord,
    ): Boolean {
        if (record.exactOccurrences.isNotEmpty() && record.valueBindings.isEmpty()) return false
        if (!record.hasMatchingValueTemplates(content)) return false

        val exactPlaceholders = record.exactOccurrences.map { occurrence -> exactPlaceholderOf(occurrence) }
        val exactCounts = SecretExpressions.countEach(exactPlaceholders)
        val semanticPlaceholders = record.valueBindings.flatMap { binding ->
            SecretExpressions.references(binding.templateValue)
        }
        val semanticCounts = SecretExpressions.countEach(semanticPlaceholders)
        return (exactCounts.keys + semanticCounts.keys).all { key ->
            val requiredCount = maxOf(exactCounts[key] ?: 0, semanticCounts[key] ?: 0)
            (placeholderCounts[key] ?: 0) >= requiredCount
        }
    }

    // An exact occurrence holds exactly one placeholder.
    private fun exactPlaceholderOf(occurrence: SecretExactOccurrence): SecretExpressionReference =
        SecretExpressions.references(occurrence.placeholder).single()

    // The manifest records of file; none if it isn't in a server directory with a manifest.
    private fun findRecords(file: Path): List<SecretFileRecord> {
        val normalizedFile = file.toAbsolutePath().normalize()
        val serverDirectory = SecretFileManifestStore.findServerDirectory(normalizedFile) ?: return emptyList()
        val inServerDirectory = normalizedFile.startsWith(serverDirectory) && normalizedFile != serverDirectory
        if (!inServerDirectory) return emptyList()

        val relativePath = serverDirectory.relativize(normalizedFile)
        val manifest = SecretFileManifestStore.load(serverDirectory)
        return manifest.recordsOf(relativePath)
    }

    // At least one record locates secrets, so every view says the file holds managed secrets: a view without
    // placeholder content then makes the file browser refuse to show the file.
    private fun resolveLocatedSecrets(content: String, records: List<SecretFileRecord>): SecretFileEditorView {
        val exactView = records.firstNotNullOfOrNull { record -> resolveExact(content, record) }
        val semanticViews = records.map { record -> resolveSemantic(content, record) }
        val resolvedSemanticView = semanticViews.firstOrNull { view -> view.contentWithPlaceholders != null }
        val placeholderView = resolvePlaceholdersCoveringARecord(content, records)
        return when {
            exactView != null -> exactView
            resolvedSemanticView != null -> resolvedSemanticView
            placeholderView != null -> placeholderView
            else -> unresolvedView(semanticViews)
        }
    }

    private fun resolvePlaceholdersCoveringARecord(
        content: String,
        records: List<SecretFileRecord>,
    ): SecretFileEditorView? {
        val placeholderView = resolvePlaceholderTemplate(content) ?: return null
        val placeholderCounts = SecretExpressions.countReferences(content)
        val coversARecord = records.any { record -> placeholdersCoverRecord(content, placeholderCounts, record) }
        return when {
            coversARecord -> placeholderView
            else -> null
        }
    }

    // The references of the semantic view that resolves the most of them, without content.
    private fun unresolvedView(semanticViews: List<SecretFileEditorView>): SecretFileEditorView {
        val mostResolvedView = semanticViews.maxByOrNull { view -> countResolved(view.references) }
        return SecretFileEditorView(
            contentWithPlaceholders = null,
            references = mostResolvedView?.references.orEmpty(),
            containsManagedSecrets = true,
        )
    }

    private fun countResolved(references: List<SecretFileReference>): Int =
        references.count { reference -> reference.status == SecretFileReferenceStatus.RESOLVED }

    private fun occurrenceHoldsItsValue(content: String, occurrence: SecretExactOccurrence, previousEnd: Int): Boolean {
        val inOrder = occurrence.start >= previousEnd && occurrence.end <= content.length
        return inOrder &&
            Sha256.hex(content.substring(occurrence.start, occurrence.end)) == occurrence.materializedValueSha256
    }

    private fun resolveExact(content: String, record: SecretFileRecord): SecretFileEditorView? {
        val placeholderContent = restoreExact(content, record) ?: return null
        val references = resolveExactReferences(content, record) ?: return null
        return SecretFileEditorView(
            contentWithPlaceholders = placeholderContent,
            references = references,
            containsManagedSecrets = true,
        )
    }

    // Semantically bound occurrences are reported through their bindings, which must all still hold their values.
    private fun resolveExactReferences(content: String, record: SecretFileRecord): List<SecretFileReference>? =
        when {
            record.exactOccurrencesSemanticallyBound -> referencesIfAllResolved(resolveSemantic(content, record))
            else -> exactOccurrenceReferences(record, SecretFileReferenceStatus.RESOLVED)
        }

    private fun referencesIfAllResolved(view: SecretFileEditorView): List<SecretFileReference>? {
        val references = view.references
        val allResolved = references.isNotEmpty() && countResolved(references) == references.size
        return when {
            allResolved -> references
            else -> null
        }
    }

    private fun resolveSemantic(content: String, record: SecretFileRecord): SecretFileEditorView {
        val resolutions = resolveSemanticBindings(content, record)
        val semanticReferences = resolutions.flatMap { resolution -> semanticReferences(resolution) }
        val unresolvedExactReferences = when {
            record.exactOccurrencesSemanticallyBound -> emptyList()
            else -> exactOccurrenceReferences(record, SecretFileReferenceStatus.UNRESOLVED)
        }
        val canRestore = unresolvedExactReferences.isEmpty() && semanticReferences.isNotEmpty()
        val placeholderContent = when {
            canRestore -> restoreResolvedSemanticBindings(content, record, resolutions, requireAll = true)
            else -> null
        }
        return SecretFileEditorView(
            contentWithPlaceholders = placeholderContent,
            references = semanticReferences + unresolvedExactReferences,
            containsManagedSecrets = record.hasBindingMetadata(),
        )
    }

    private fun semanticReferences(resolution: SecretValueResolution): List<SecretFileReference> =
        SecretExpressions.references(resolution.binding.templateValue).map { reference ->
            SecretFileReference(
                secret = reference.key,
                source = reference.source,
                status = resolution.status,
                configurationPath = resolution.binding.configurationPath,
            )
        }

    private fun exactOccurrenceReferences(
        record: SecretFileRecord,
        status: SecretFileReferenceStatus,
    ): List<SecretFileReference> = record.exactOccurrences.map { occurrence ->
        SecretFileReference(
            secret = occurrence.secretKey,
            source = SecretExpressions.references(occurrence.placeholder).single().source,
            status = status,
        )
    }

    private fun resolveSemanticBindings(
        content: String,
        record: SecretFileRecord,
    ): List<SecretValueResolution> {
        val contentMatchesRecord = record.materializedContentSha256 == Sha256.hex(content)
        val valuesByType = readValuesByType(content, record.valueBindings)
        val resolutions = record.valueBindings.map { binding ->
            resolveBinding(binding, valuesByType, contentMatchesRecord)
        }
        return resolutions
    }

    // A binding is resolved while its value is still the one written; a value at a list index counts only while the
    // whole file is unchanged, because a list edit can move another value to that index.
    private fun resolveBinding(
        binding: SecretValueBinding,
        valuesByType: Map<ConfiguratorType, Map<List<String>, String>?>,
        contentMatchesRecord: Boolean,
    ): SecretValueResolution {
        val value = valuesByType[binding.type]?.get(binding.configurationPath)
        val status = when {
            !contentMatchesRecord && hasUnstableListPath(binding) -> SecretFileReferenceStatus.UNRESOLVED
            value == null -> SecretFileReferenceStatus.UNRESOLVED
            Sha256.hex(value) == binding.materializedValueSha256 -> SecretFileReferenceStatus.RESOLVED
            else -> SecretFileReferenceStatus.DRIFTED
        }
        return SecretValueResolution(binding, status)
    }

    private fun restoreResolvedSemanticBindings(
        content: String,
        record: SecretFileRecord,
        resolutions: List<SecretValueResolution>,
        requireAll: Boolean,
    ): String? {
        val resolvedBindings = resolutions
            .filter { resolution -> resolution.status == SecretFileReferenceStatus.RESOLVED }
            .map(SecretValueResolution::binding)
        val allResolved = resolvedBindings.size == resolutions.size
        val replacements = resolvedBindings.associate { binding -> binding.configurationPath to binding.templateValue }
        // An editor save records each template as its own materialized value, and the content already holds the
        // templates. Rendering them again would rewrite quoting, indentation and list formatting.
        val recordCameFromEditorSave = allResolved && resolvedBindings.all { binding -> holdsItsTemplate(binding) }
        return when {
            requireAll && !allResolved -> null
            replacements.isEmpty() -> null
            recordCameFromEditorSave -> content
            else -> renderTemplates(content, record, replacements)
        }
    }

    private fun holdsItsTemplate(binding: SecretValueBinding): Boolean =
        binding.materializedValueSha256 == Sha256.hex(binding.templateValue)

    private fun renderTemplates(
        content: String,
        record: SecretFileRecord,
        replacements: Map<List<String>, String>,
    ): String? {
        val bindingTypes = record.valueBindings.map(SecretValueBinding::type).distinct()
        val type = bindingTypes.singleOrNull() ?: return null
        val templates = replacements.mapValues { (_, template) -> ScalarValue.Text(template) }
        return ConfiguratorFileValues.renderWithValues(content, type, templates)
    }

    private fun resolvePlaceholderTemplate(content: String): SecretFileEditorView? {
        val references = SecretExpressions.references(content).map { reference ->
            SecretFileReference(
                secret = reference.key,
                source = reference.source,
                status = SecretFileReferenceStatus.RESOLVED,
            )
        }
        if (references.isEmpty()) return null
        return SecretFileEditorView(content, references, containsManagedSecrets = true)
    }

    private fun hasUnstableListPath(binding: SecretValueBinding): Boolean {
        if (!binding.type.format.pathsIndexLists) return false
        return binding.configurationPath.any { segment -> segment.toIntOrNull() != null }
    }

    private fun unmanagedView(): SecretFileEditorView =
        SecretFileEditorView(null, emptyList(), containsManagedSecrets = false)

    private fun managedUnresolvedView(): SecretFileEditorView =
        SecretFileEditorView(null, emptyList(), containsManagedSecrets = true)
}
