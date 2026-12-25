package app.simplecloud.serverhost.runtime.secrets.controller

internal class FakeControllerSharedKeyGateway : ControllerSharedKeyGateway {
    var getEncryptionKeyCalls = 0
        private set
    var registerEncryptionKeyCalls = 0
        private set

    var getEncryptionKeyHandler: () -> EncryptionKey? = { null }
    var registerEncryptionKeyHandler: (String, String) -> EncryptionKeyRegistration = { _, _ ->
        error("Unexpected encryption-key registration")
    }

    override suspend fun getEncryptionKey(): EncryptionKey? {
        getEncryptionKeyCalls++
        return getEncryptionKeyHandler()
    }

    override suspend fun registerEncryptionKey(
        publicKeyPem: String,
        serverhostId: String,
    ): EncryptionKeyRegistration {
        registerEncryptionKeyCalls++
        return registerEncryptionKeyHandler(publicKeyPem, serverhostId)
    }
}
