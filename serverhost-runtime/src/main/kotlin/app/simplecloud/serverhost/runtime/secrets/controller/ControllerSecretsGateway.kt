package app.simplecloud.serverhost.runtime.secrets.controller

/**
 * The controller's endpoints for the network's encrypted secrets. The secrets provider and the Velocity secret
 * provisioner reach the controller only through it, so their tests can stand in for the controller.
 */
internal interface ControllerSecretsGateway {
    suspend fun listEncryptedSecrets(): EncryptedSecrets

    suspend fun createEncryptedSecret(
        key: String,
        encryptedValue: String,
        fingerprint: String,
    )
}
