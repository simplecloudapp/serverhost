package app.simplecloud.serverhost.runtime.secrets.controller

import app.simplecloud.controller.web.apis.SecretsApi
import app.simplecloud.controller.web.models.ModelsListEncryptedSecretsResponse
import app.simplecloud.controller.web.models.ModelsWriteEncryptedSecretRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class GeneratedControllerSecretsGateway(
    private val secretsApi: SecretsApi,
    private val networkId: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ControllerSecretsGateway {

    override suspend fun listEncryptedSecrets(): EncryptedSecrets = withContext(ioDispatcher) {
        secretsApi.listEncryptedSecrets(networkId).toEncryptedSecrets()
    }

    override suspend fun createEncryptedSecret(
        key: String,
        encryptedValue: String,
        fingerprint: String,
    ) = withContext(ioDispatcher) {
        secretsApi.createEncryptedSecret(
            networkId,
            ModelsWriteEncryptedSecretRequest(
                encryptedValue = encryptedValue,
                key = key,
                keyFingerprint = fingerprint,
            ),
        )
        Unit
    }
}

private fun ModelsListEncryptedSecretsResponse.toEncryptedSecrets() = EncryptedSecrets(
    secrets = secrets.orEmpty().map { secret ->
        val key = requireNotNull(secret.key) {
            "Encrypted secret is missing its key"
        }
        EncryptedSecret(
            key = key,
            encryptedValue = requireNotNull(secret.encryptedValue) {
                "Encrypted secret '$key' is missing encrypted_value"
            },
        )
    },
    fingerprint = requireNotNull(keyFingerprint) {
        "Encrypted-secrets response is missing key_fingerprint"
    },
)
