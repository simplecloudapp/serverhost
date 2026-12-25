package app.simplecloud.serverhost.runtime.secrets.files

internal data class SecretValueResolution(
    val binding: SecretValueBinding,
    val status: SecretFileReferenceStatus,
)
