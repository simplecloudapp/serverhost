package app.simplecloud.serverhost.runtime.secrets.files

internal data class SecretExpressionReference(
    val source: SecretExpressionSource,
    val key: String,
) {
    // Names the key the way the dashboard lists it, so that the user knows what to add or fix.
    private val label: String
        get() = when (source) {
            SecretExpressionSource.SECRETS -> "secret '$key'"
            SecretExpressionSource.ENVIRONMENT_VARIABLES -> "environment variable '$key'"
        }

    fun missingValueMessage(): String = "Missing $label"

    fun invalidValueMessage(type: SecretValueType): String =
        "The value of $label must be ${type.requirement} for '| ${type.filterName}'"

    override fun toString(): String = "${source.contextSection}.$key"
}
