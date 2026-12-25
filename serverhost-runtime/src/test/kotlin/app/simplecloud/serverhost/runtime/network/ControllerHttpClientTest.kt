package app.simplecloud.serverhost.runtime.network

import app.simplecloud.controller.web.apis.SecretsApi
import app.simplecloud.controller.web.apis.ServerhostsApi
import app.simplecloud.controller.web.apis.ServersApi
import app.simplecloud.controller.web.models.ModelsRegisterEncryptionKeyRequest
import app.simplecloud.controller.web.models.ModelsRegisterServerhostRequest
import app.simplecloud.controller.web.models.ModelsVerifyServerhostRequest
import app.simplecloud.controller.web.models.ModelsWriteEncryptedSecretRequest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals

class ControllerHttpClientTest {

    @Test
    fun `generated controller operations retain network headers with isolated credentials`() {
        for (credential in listOf("first-network-credential", "second-network-credential")) {
            val credentials = NetworkCredentials("network-id", credential)
            val client = createControllerHttpClient(credentials).newBuilder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    assertEquals(credential, request.header("X-Network-Credential"))
                    assertEquals("network-id", request.header("X-Network-ID"))
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()
            val serverhosts = ServerhostsApi("https://controller.example", client)
            serverhosts.verifyServerhost("network-id", ModelsVerifyServerhostRequest(serverhostId = "host"))
            serverhosts.registerServerhost(
                "network-id",
                ModelsRegisterServerhostRequest(hostName = "host", maximumMemory = 1024),
            )
            val secrets = SecretsApi("https://controller.example", client)
            secrets.getEncryptionKey("network-id")
            secrets.registerEncryptionKey(
                "network-id",
                ModelsRegisterEncryptionKeyRequest(publicKeyPem = "key", serverhostId = "host"),
            )
            secrets.listEncryptedSecrets("network-id")
            secrets.createEncryptedSecret(
                "network-id",
                ModelsWriteEncryptedSecretRequest(
                    key = "key",
                    encryptedValue = "encrypted",
                    keyFingerprint = "fingerprint",
                ),
            )
            ServersApi("https://controller.example", client).listServers("network-id", serverhostId = "host")
        }
    }
}
