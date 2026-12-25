package app.simplecloud.serverhost.runtime.secrets.files

internal data class MaterializedSecretText(
    val content: String,
    val occurrences: List<SecretExactOccurrence>,
    val substitutions: Int = occurrences.size,
)
