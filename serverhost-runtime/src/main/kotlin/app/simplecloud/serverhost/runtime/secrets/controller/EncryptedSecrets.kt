package app.simplecloud.serverhost.runtime.secrets.controller

internal data class EncryptedSecrets(
    val secrets: List<EncryptedSecret>,
    val fingerprint: String,
)
