package app.simplecloud.serverhost.runtime.rest.auth

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.auth.model.RestApiJwtPermission
import app.simplecloud.serverhost.runtime.rest.controller.ControllerTokenVerifier
import io.ktor.http.Headers
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RestApiAuthTest {

    private val controller = MockWebServer()
    private val auth = RestApiAuth(
        tokenVerifier = ControllerTokenVerifier(controller.url("/").toString(), OkHttpClient()),
        expectedNetworkId = NETWORK_ID,
        serverhostId = SERVERHOST_ID,
        installRootId = "install-root",
    )

    @AfterTest
    fun stopController() {
        controller.shutdown()
    }

    @Test
    fun `returns the token's permissions in this network once the controller verified it`() {
        controller.enqueue(confirmation())
        val token = tokenWithClaims(
            """{"organizations":[""" +
                """{"networkId":"other-network","permissions":[{"resource":"*","action":"*"}]},""" +
                """{"networkId":"$NETWORK_ID","permissions":[{"resource":"filebrowser","action":"read"}]}]}""",
        )

        val request = authenticate(headers(token = token))

        assertEquals(listOf(RestApiJwtPermission(resource = "filebrowser", action = "read")), request.permissions)
    }

    @Test
    fun `refuses a request without or with another network ID before asking the controller`() {
        val missing = refusal(headers(networkId = null))
        val mismatched = refusal(headers(networkId = "other-network"))

        assertEquals(HttpStatusCode.Unauthorized, missing.status)
        assertEquals(HttpStatusCode.Forbidden, mismatched.status)
        assertEquals(0, controller.requestCount)
    }

    @Test
    fun `refuses a request without a bearer token`() {
        val missing = refusal(headers(authorization = null))
        val basic = refusal(headers(authorization = "Basic dXNlcjpwYXNz"))

        assertEquals(HttpStatusCode.Unauthorized, missing.status)
        assertEquals(HttpStatusCode.Unauthorized, basic.status)
        assertEquals(0, controller.requestCount)
    }

    @Test
    fun `answers 401 when the controller rejects the token or confirms another serverhost or network`() {
        controller.enqueue(MockResponse().setResponseCode(401))
        controller.enqueue(confirmation(serverhostId = "other-serverhost"))
        controller.enqueue(confirmation(networkId = "other-network"))

        val rejected = refusal(headers())
        val otherServerhost = refusal(headers())
        val otherNetwork = refusal(headers())

        assertEquals(HttpStatusCode.Unauthorized, rejected.status)
        assertEquals(HttpStatusCode.Unauthorized, otherServerhost.status)
        assertEquals(HttpStatusCode.Unauthorized, otherNetwork.status)
    }

    @Test
    fun `answers 503 when the controller can't verify the token`() {
        controller.enqueue(MockResponse().setResponseCode(500))

        val unavailable = refusal(headers())

        assertEquals(HttpStatusCode.ServiceUnavailable, unavailable.status)
    }

    @Test
    fun `refuses a verified token whose claims can't be read`() {
        controller.enqueue(confirmation())
        controller.enqueue(confirmation())
        controller.enqueue(confirmation())

        val withoutPayload = refusal(headers(token = "header-only"))
        val notBase64 = refusal(headers(token = "header.%%%.signature"))
        val notClaims = refusal(headers(token = tokenWithClaims("[1, 2]")))

        assertEquals("Invalid token", withoutPayload.message)
        assertEquals("Invalid token", notBase64.message)
        assertEquals("Invalid token claims", notClaims.message)
        assertEquals(HttpStatusCode.Unauthorized, notClaims.status)
    }

    private fun authenticate(headers: Headers): AuthenticatedRestApiRequest = runBlocking { auth.authenticate(headers) }

    private fun refusal(headers: Headers): RestApiRequestException =
        assertFailsWith<RestApiRequestException> { authenticate(headers) }

    private fun headers(
        networkId: String? = NETWORK_ID,
        token: String = tokenWithClaims("{}"),
        authorization: String? = "Bearer $token",
    ): Headers {
        val values = buildMap {
            if (networkId != null) {
                put("X-Network-ID", listOf(networkId))
            }
            if (authorization != null) {
                put("Authorization", listOf(authorization))
            }
        }
        return headersOf(*values.toList().toTypedArray())
    }

    private fun tokenWithClaims(claimsJson: String): String {
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(claimsJson.toByteArray())
        return "header.$payload.signature"
    }

    private fun confirmation(networkId: String = NETWORK_ID, serverhostId: String = SERVERHOST_ID): MockResponse =
        MockResponse().setBody("""{"valid":true,"network_id":"$networkId","serverhost_id":"$serverhostId"}""")

    private companion object {
        const val NETWORK_ID = "network-1"
        const val SERVERHOST_ID = "serverhost-1"
    }
}
