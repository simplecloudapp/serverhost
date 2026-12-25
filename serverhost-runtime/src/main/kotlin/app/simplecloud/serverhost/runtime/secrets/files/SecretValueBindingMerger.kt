package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorFileValues
import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.runtime.secrets.Sha256
import java.nio.file.Path

/**
 * Collects the value bindings of one file from three sources: its record, the configurators and the configuration
 * values of its template that hold placeholders.
 */
internal object SecretValueBindingMerger {

    /**
     * The bindings of the [template]'s base record, the [configured] ones and those discovered in the template, by
     * location. Configured bindings must still fit the content of the [snapshot] and the [values].
     */
    fun merge(
        snapshot: SecretFileSnapshot,
        template: SecretTemplateRestorer.RestoredTemplate,
        configured: List<SecretValueBinding>,
        values: SecretExpressionValues,
    ): List<SecretValueBinding> {
        validateConfiguredBindings(snapshot.content, configured, values)
        val discovered = discoverValueBindings(snapshot.relativePath, template.content, values)
        return mergeValueBindings(template.baseRecord.valueBindings, configured, discovered)
    }

    private fun validateConfiguredBindings(
        content: String,
        bindings: List<SecretValueBinding>,
        values: SecretExpressionValues,
    ) {
        for (binding in bindings) {
            validateConfiguredBinding(content, binding, values)
        }
    }

    private fun validateConfiguredBinding(
        content: String,
        binding: SecretValueBinding,
        values: SecretExpressionValues,
    ) {
        require(SecretExpressions.keys(binding.templateValue) == binding.secretKeys) {
            "Configured secret binding metadata does not match its template"
        }
        val materializedValue = SecretExpressions.resolve(binding.templateValue, values)
        require(Sha256.hex(materializedValue) == binding.materializedValueSha256) {
            "Configured secret binding fingerprint is stale"
        }
        val currentValues = requireNotNull(binding.type.format.readValues(content)) {
            "Configured secret binding file cannot be parsed as ${binding.type.name}"
        }
        val currentValue = requireNotNull(currentValues[binding.configurationPath]) {
            "Configured secret binding path does not exist: ${binding.configurationPath.joinToString(".")}"
        }
        require(
            currentValue == binding.templateValue || Sha256.hex(currentValue) == binding.materializedValueSha256,
        ) {
            "Configured secret binding value changed before secret application"
        }
    }

    private fun discoverValueBindings(
        relativePath: Path,
        templateContent: String,
        values: SecretExpressionValues,
    ): List<SecretValueBinding> {
        val type = ConfiguratorFileValues.inferType(relativePath) ?: return emptyList()
        val templateValues = type.format.readValues(templateContent) ?: return emptyList()
        val valuesWithPlaceholders = templateValues.filterValues { value ->
            SecretExpressions.pattern.containsMatchIn(value)
        }
        return valuesWithPlaceholders.map { (configurationPath, templateValue) ->
            discoveredBinding(type, configurationPath, templateValue, relativePath, values)
        }
    }

    private fun discoveredBinding(
        type: ConfiguratorType,
        configurationPath: List<String>,
        templateValue: String,
        relativePath: Path,
        values: SecretExpressionValues,
    ): SecretValueBinding {
        val substitution = SecretPlaceholderSubstitution.substituteText(templateValue, relativePath, values)
        val materializedValue = substitution.content
        return SecretValueBinding(
            type = type,
            configurationPath = configurationPath,
            templateValue = templateValue,
            materializedValueSha256 = Sha256.hex(materializedValue),
            secretKeys = SecretExpressions.keys(templateValue),
        )
    }

    // The existing and configured bindings by location, configured ones winning. A discovered binding refreshes one
    // with the same template or fills a location without a binding, but never replaces one with another template.
    private fun mergeValueBindings(
        existing: List<SecretValueBinding>,
        configured: List<SecretValueBinding>,
        discovered: List<SecretValueBinding>,
    ): List<SecretValueBinding> {
        val knownBindings = (existing + configured).associateBy(SecretValueBinding::location)
        val fittingDiscovered = discovered.filter { binding ->
            fitsKnownBinding(knownBindings[binding.location], binding)
        }
        val mergedBindings = knownBindings + fittingDiscovered.associateBy(SecretValueBinding::location)
        return mergedBindings.values.toList()
    }

    private fun fitsKnownBinding(knownBinding: SecretValueBinding?, discoveredBinding: SecretValueBinding): Boolean =
        knownBinding == null || knownBinding.templateValue == discoveredBinding.templateValue
}
