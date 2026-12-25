package app.simplecloud.serverhost.runtime.secrets.controller

/**
 * The controller's encryption-key endpoints, which settle the network's shared public key. `SharedKeyManager` reaches
 * the controller only through it, so its tests can stand in for the controller.
 */
internal interface ControllerSharedKeyGateway {
    suspend fun getEncryptionKey(): EncryptionKey?

    suspend fun registerEncryptionKey(
        publicKeyPem: String,
        serverhostId: String,
    ): EncryptionKeyRegistration
}
