package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorFileValues
import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.configurator.ScalarValue
import app.simplecloud.serverhost.runtime.secrets.Sha256
import java.nio.file.Path

/**
 * Replaces the placeholders of a template by their values, as text or through the parsed configuration values, and
 * checks whether a text replacement left each configuration value as the bindings expect it.
 */
internal object SecretPlaceholderSubstitution {

    /** Replaces each placeholder in [template] by its value and records where each value ends up. */
    fun substituteText(
        template: String,
        relativePath: Path,
        values: SecretExpressionValues,
    ): MaterializedSecretText {
        val matches = SecretExpressions.pattern.findAll(template).toList()
        val textStarts = listOf(0) + matches.map { match -> match.range.last + 1 }
        val output = StringBuilder(template.length)
        val occurrences = buildList {
            for ((match, textStart) in matches.zip(textStarts)) {
                output.append(template, textStart, match.range.first)
                val reference = SecretExpressions.reference(match)
                val value = SecretExpressions.valueOf(match, values, relativePath)
                val valueStart = output.length
                output.append(value)
                add(SecretExactOccurrence(reference.key, match.value, valueStart, output.length, Sha256.hex(value)))
            }
        }
        output.append(template, textStarts.last(), template.length)
        return MaterializedSecretText(output.toString(), occurrences)
    }

    /**
     * Whether the text substitution leaves each value as the bindings expect it. Otherwise, the values are rendered
     * through the parsed file: when a value needs escaping or a placeholder asks for a type.
     */
    fun checkSubstitution(
        snapshot: SecretFileSnapshot,
        text: MaterializedSecretText,
        templateContent: String,
        bindings: List<SecretValueBinding>,
        values: SecretExpressionValues,
    ): CheckedSubstitution {
        val types = bindings.map(SecretValueBinding::type).distinct()
        if (types.size > 1) return CheckedSubstitution.Unresolved
        val type = types.singleOrNull() ?: ConfiguratorFileValues.inferType(snapshot.relativePath)
            ?: return CheckedSubstitution.Text
        val templateValues = type.format.readValues(templateContent) ?: return CheckedSubstitution.Unresolved
        val active = findActiveBindings(bindings, type, templateValues)
        if (!placeholdersMatchBindings(templateContent, active)) return CheckedSubstitution.Unresolved

        val replacements = active.associate { binding ->
            binding.configurationPath to scalarValue(binding, type, values)
        }
        // Text keeps the quotes around a typed placeholder, and its values still read back as the same text.
        val typed = replacements.values.any { value -> value !is ScalarValue.Text }
        val expected = templateValues + replacements.mapValues { (_, value) -> value.text }
        return when {
            typed -> renderValues(templateContent, type, active, replacements)
            type.format.readValues(text.content) == expected -> CheckedSubstitution.Text
            text.content == snapshot.content || active.isEmpty() -> CheckedSubstitution.Unresolved
            else -> renderValues(templateContent, type, active, replacements)
        }
    }

    /**
     * The value of [binding] as its file holds it. In YAML, JSON and TOML, a typed placeholder must be the whole value,
     * since a value combined with other text can only be text. Properties and text files only check the type.
     */
    private fun scalarValue(
        binding: SecretValueBinding,
        type: ConfiguratorType,
        values: SecretExpressionValues,
    ): ScalarValue {
        val text = SecretExpressions.resolve(binding.templateValue, values)
        if (!type.format.typedScalars) return ScalarValue.Text(text)

        val typedPlaceholder = SecretExpressions.pattern.findAll(binding.templateValue)
            .firstOrNull { match -> SecretExpressions.type(match) != null }
            ?: return ScalarValue.Text(text)
        val wholeValue = requireNotNull(SecretExpressions.pattern.matchEntire(binding.templateValue)) {
            "${typedPlaceholder.value} must be the whole value at ${binding.configurationPath.joinToString(".")}"
        }
        // The text is already checked and spelled as the type reads back.
        return checkNotNull(SecretExpressions.type(wholeValue)?.parse(text))
    }

    private fun renderValues(
        templateContent: String,
        type: ConfiguratorType,
        active: List<SecretValueBinding>,
        replacements: Map<List<String>, ScalarValue>,
    ): CheckedSubstitution.Rendered {
        val content = requireNotNull(
            ConfiguratorFileValues.renderWithValues(templateContent, type, replacements),
        ) { "Could not apply secret values safely as ${type.name}" }
        val substitutions = active.sumOf { binding -> SecretExpressions.references(binding.templateValue).size }
        val locations = active.map(SecretValueBinding::location).toSet()
        return CheckedSubstitution.Rendered(content, substitutions, locations)
    }

    // The bindings whose template is still the value at their path and holds a placeholder.
    private fun findActiveBindings(
        bindings: List<SecretValueBinding>,
        type: ConfiguratorType,
        templateValues: Map<List<String>, String>,
    ): List<SecretValueBinding> = bindings.filter { binding -> isActive(binding, type, templateValues) }

    private fun isActive(
        binding: SecretValueBinding,
        type: ConfiguratorType,
        templateValues: Map<List<String>, String>,
    ): Boolean =
        binding.type == type &&
            templateValues[binding.configurationPath] == binding.templateValue &&
            SecretExpressions.pattern.containsMatchIn(binding.templateValue)

    // Whether the file holds exactly the placeholders of the bindings, each as often, so that no placeholder lies
    // outside a binding.
    private fun placeholdersMatchBindings(templateContent: String, bindings: List<SecretValueBinding>): Boolean {
        val filePlaceholders = SecretExpressions.references(templateContent)
        val bindingPlaceholders = bindings.flatMap { binding -> SecretExpressions.references(binding.templateValue) }
        return SecretExpressions.countEach(filePlaceholders) == SecretExpressions.countEach(bindingPlaceholders)
    }
}
