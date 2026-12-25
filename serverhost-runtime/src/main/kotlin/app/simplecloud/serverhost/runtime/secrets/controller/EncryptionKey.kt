package app.simplecloud.serverhost.runtime.secrets.controller

internal data class EncryptionKey(
    val publicKeyPem: String,
    val fingerprint: String,
)
