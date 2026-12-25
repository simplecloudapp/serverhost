package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

/** Placeholders such as `{{ secrets.KEY }}` or `{{ env.KEY | int }}`, with an optional [SecretValueType]. */
internal object SecretExpressions {
    private val sourceNames = SecretExpressionSource.entries.joinToString("|") { source -> source.contextSection }
    val pattern = Regex("\\{\\{\\s*($sourceNames)\\.\\s*([^{}|]+?)\\s*(?:\\|\\s*([^{}]*?)\\s*)?}}")

    fun reference(match: MatchResult): SecretExpressionReference = SecretExpressionReference(
        source = SecretExpressionSource.fromContextSection(match.groupValues[1]),
        key = match.groupValues[2].trim(),
    )

    fun references(value: String): List<SecretExpressionReference> = pattern.findAll(value)
        .map(::reference)
        .toList()

    /** How often each placeholder occurs in [value]. */
    fun countReferences(value: String): Map<SecretExpressionReference, Int> {
        val references = references(value)
        return countEach(references)
    }

    /** How often each reference occurs in [references]. */
    fun countEach(references: List<SecretExpressionReference>): Map<SecretExpressionReference, Int> =
        references.groupingBy { reference -> reference }.eachCount()

    /**
     * The keys of the `{{ secrets.* }}` placeholders in [value], which a binding stores as its `secrets`. Environment
     * variable placeholders are left out: bindings saved before they existed list only secret keys, and a configured
     * binding is checked by comparing its stored keys with the keys of its template.
     */
    fun keys(value: String): List<String> = references(value)
        .filter { reference -> reference.source == SecretExpressionSource.SECRETS }
        .map(SecretExpressionReference::key)

    /** The type that the placeholder [match] asks for, or null for text. Throws for a type that doesn't exist. */
    fun type(match: MatchResult): SecretValueType? {
        val name = match.groups[3]?.value ?: return null
        return requireNotNull(SecretValueType.fromFilterName(name)) {
            "Unknown type '$name' in ${match.value}. Use int, bool or float."
        }
    }

    /**
     * The value of the placeholder [match], spelled as its type reads back. Throws if [values] has none or it doesn't
     * fit the type; the message names the placeholder and the [file], never the value.
     */
    fun valueOf(match: MatchResult, values: SecretExpressionValues, file: Path? = null): String {
        val reference = reference(match)
        val value = values[reference]
            ?: throw IllegalArgumentException(withFile(reference.missingValueMessage(), "required by", file))
        val type = type(match) ?: return value
        val typed = type.parse(value)
            ?: throw IllegalArgumentException(withFile(reference.invalidValueMessage(type), "in", file))
        return typed.text
    }

    private fun withFile(message: String, preposition: String, file: Path?): String = when (file) {
        null -> message
        else -> "$message $preposition secret-managed file: $file"
    }

    fun resolve(value: String, values: SecretExpressionValues): String = pattern.replace(value) { match ->
        valueOf(match, values)
    }
}
