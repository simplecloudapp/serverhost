package app.simplecloud.serverhost.runtime.secrets.controller

internal class FakeControllerSecretsGateway : ControllerSecretsGateway {
    var listEncryptedSecretsCalls = 0
        private set
    var createEncryptedSecretCalls = 0
        private set

    var listEncryptedSecretsHandler: () -> EncryptedSecrets = {
        error("Unexpected encrypted-secrets request")
    }
    var createEncryptedSecretHandler: (String, String, String) -> Unit = { _, _, _ ->
        error("Unexpected encrypted-secret creation")
    }

    override suspend fun listEncryptedSecrets(): EncryptedSecrets {
        listEncryptedSecretsCalls++
        return listEncryptedSecretsHandler()
    }

    override suspend fun createEncryptedSecret(
        key: String,
        encryptedValue: String,
        fingerprint: String,
    ) {
        createEncryptedSecretCalls++
        createEncryptedSecretHandler(key, encryptedValue, fingerprint)
    }
}
