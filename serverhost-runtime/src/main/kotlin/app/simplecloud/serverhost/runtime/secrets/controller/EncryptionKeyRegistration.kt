package app.simplecloud.serverhost.runtime.secrets.controller

internal data class EncryptionKeyRegistration(
    val submittedKeyIsCanonical: Boolean,
    val publicKeyPem: String,
    val fingerprint: String,
)
