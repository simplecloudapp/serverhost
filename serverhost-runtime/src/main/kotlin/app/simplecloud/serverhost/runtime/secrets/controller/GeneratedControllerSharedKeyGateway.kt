package app.simplecloud.serverhost.runtime.secrets.controller

import app.simplecloud.controller.web.apis.SecretsApi
import app.simplecloud.controller.web.infrastructure.ClientException
import app.simplecloud.controller.web.models.ModelsEncryptionKeyResponse
import app.simplecloud.controller.web.models.ModelsRegisterEncryptionKeyRequest
import app.simplecloud.controller.web.models.ModelsRegisterEncryptionKeyResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class GeneratedControllerSharedKeyGateway(
    private val secretsApi: SecretsApi,
    private val networkId: String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ControllerSharedKeyGateway {

    override suspend fun getEncryptionKey(): EncryptionKey? = withContext(ioDispatcher) {
        try {
            secretsApi.getEncryptionKey(networkId).toEncryptionKey()
        } catch (exception: ClientException) {
            when (exception.statusCode) {
                NOT_FOUND_STATUS -> null
                else -> throw exception
            }
        }
    }

    override suspend fun registerEncryptionKey(
        publicKeyPem: String,
        serverhostId: String,
    ): EncryptionKeyRegistration = withContext(ioDispatcher) {
        secretsApi.registerEncryptionKey(
            networkId,
            ModelsRegisterEncryptionKeyRequest(
                publicKeyPem = publicKeyPem,
                serverhostId = serverhostId,
            ),
        ).toEncryptionKeyRegistration()
    }

    private companion object {
        const val NOT_FOUND_STATUS = 404
    }
}

private fun ModelsEncryptionKeyResponse.toEncryptionKey() = EncryptionKey(
    publicKeyPem = requireNotNull(publicKeyPem) {
        "Encryption-key response is missing public_key_pem"
    },
    fingerprint = requireNotNull(keyFingerprint) {
        "Encryption-key response is missing key_fingerprint"
    },
)

private fun ModelsRegisterEncryptionKeyResponse.toEncryptionKeyRegistration() = EncryptionKeyRegistration(
    submittedKeyIsCanonical = requireNotNull(accepted) {
        "Encryption-key registration response is missing accepted"
    },
    publicKeyPem = requireNotNull(publicKeyPem) {
        "Encryption-key registration response is missing public_key_pem"
    },
    fingerprint = requireNotNull(keyFingerprint) {
        "Encryption-key registration response is missing key_fingerprint"
    },
)
