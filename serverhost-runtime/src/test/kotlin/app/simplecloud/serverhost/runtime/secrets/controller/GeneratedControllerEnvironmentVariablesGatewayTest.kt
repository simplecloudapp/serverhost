package app.simplecloud.serverhost.runtime.secrets.controller

import app.simplecloud.controller.web.apis.EnvironmentVariablesApi
import app.simplecloud.controller.web.infrastructure.ClientException
import app.simplecloud.serverhost.runtime.network.NetworkCredentials
import app.simplecloud.serverhost.runtime.network.createControllerHttpClient
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GeneratedControllerEnvironmentVariablesGatewayTest {

    @Test
    fun `reads plaintext values with network authentication and preserves empty strings`() = runTest {
        val gateway =
            gateway(
                """{"environment_variables":[{"key":"HOST","value":"db.internal"},{"key":"EMPTY","value":""}],"count":2}""",
            )

        assertEquals(mapOf("HOST" to "db.internal", "EMPTY" to ""), gateway.listEnvironmentVariables())
    }

    @Test
    fun `accepts an empty list and rejects incomplete responses`() = runTest {
        assertEquals(emptyMap(), gateway("""{"environment_variables":[],"count":0}""").listEnvironmentVariables())
        for (body in listOf(
            "{}",
            """{"environment_variables":[{"value":"example"}]}""",
            """{"environment_variables":[{"key":"HOST"}]}""",
        )) {
            assertFailsWith<IllegalArgumentException> { gateway(body).listEnvironmentVariables() }
        }
    }

    @Test
    fun `propagates authorization failures`() = runTest {
        assertFailsWith<ClientException> {
            gateway("""{"error":"unauthorized"}""", 401).listEnvironmentVariables()
        }
    }

    private fun gateway(body: String, status: Int = 200): ControllerEnvironmentVariablesGateway {
        val credentials = NetworkCredentials("network-1", "network-credential")
        val client = createControllerHttpClient(credentials).newBuilder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            assertEquals("/v0/environment-variables", request.url.encodedPath)
            assertEquals("network-1", request.header("X-Network-ID"))
            assertEquals("network-credential", request.header("X-Network-Credential"))
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("test response")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        return GeneratedControllerEnvironmentVariablesGateway(
            EnvironmentVariablesApi("https://controller.example", client),
            "network-1",
        )
    }
}
