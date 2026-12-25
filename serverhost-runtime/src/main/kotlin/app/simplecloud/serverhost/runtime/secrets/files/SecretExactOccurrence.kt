package app.simplecloud.serverhost.runtime.secrets.files

internal data class SecretExactOccurrence(
    val secretKey: String,
    val placeholder: String,
    val start: Int,
    val end: Int,
    val materializedValueSha256: String,
)
