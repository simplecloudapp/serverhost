package app.simplecloud.serverhost.runtime.secrets.controller

internal data class EncryptedSecret(
    val key: String,
    val encryptedValue: String,
)
