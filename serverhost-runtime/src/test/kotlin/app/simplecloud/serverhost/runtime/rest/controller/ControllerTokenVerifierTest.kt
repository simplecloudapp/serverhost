package app.simplecloud.serverhost.runtime.rest.controller

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ControllerTokenVerifierTest {

    private val controller = MockWebServer()
    private val verifier = ControllerTokenVerifier(controller.url("/").toString(), OkHttpClient())

    @AfterTest
    fun stopController() {
        controller.shutdown()
    }

    @Test
    fun `asks the controller with the user's token for this network and serverhost`() {
        controller.enqueue(confirmation(networkId = NETWORK_ID, serverhostId = SERVERHOST_ID))

        val verification = verify()
        val request = controller.takeRequest()

        assertEquals(TokenVerification.Verified, verification)
        assertEquals("/v0/serverhosts/verify", request.path)
        assertEquals(NETWORK_ID, request.getHeader("X-Network-ID"))
        assertEquals("Bearer user-token", request.getHeader("Authorization"))
        assertEquals("""{"serverhost_id":"$SERVERHOST_ID"}""", request.body.readUtf8())
    }

    @Test
    fun `rejects a token the controller confirms for another serverhost or network, or not at all`() {
        controller.enqueue(confirmation(networkId = NETWORK_ID, serverhostId = "other-serverhost"))
        controller.enqueue(confirmation(networkId = "other-network", serverhostId = SERVERHOST_ID))
        controller.enqueue(confirmation(networkId = NETWORK_ID, serverhostId = SERVERHOST_ID, valid = false))

        val otherServerhost = verify()
        val otherNetwork = verify()
        val invalid = verify()

        assertIs<TokenVerification.Rejected>(otherServerhost)
        assertIs<TokenVerification.Rejected>(otherNetwork)
        assertIs<TokenVerification.Rejected>(invalid)
    }

    @Test
    fun `rejects a token the controller refuses with a client error`() {
        controller.enqueue(MockResponse().setResponseCode(401))
        controller.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"serverhost not found"}"""))

        val unauthorized = verify()
        val notFound = verify()

        assertEquals(TokenVerification.Rejected("the controller answered HTTP 401"), unauthorized)
        assertEquals(TokenVerification.Rejected("the controller answered HTTP 404"), notFound)
    }

    // Traefik's answer while no controller replica is ready.
    @Test
    fun `is unavailable when a 404 comes without the controller's error body`() {
        controller.enqueue(MockResponse().setResponseCode(404).setBody("404 page not found"))

        val proxyNotFound = verify()

        val expected = TokenVerification.Unavailable("the controller answered HTTP 404 without its error body")
        assertEquals(expected, proxyNotFound)
    }

    @Test
    fun `is unavailable when the controller asks to try again later`() {
        // OkHttp repeats a request once after a 408, so the controller answers it twice.
        controller.enqueue(MockResponse().setResponseCode(408))
        controller.enqueue(MockResponse().setResponseCode(408))
        controller.enqueue(MockResponse().setResponseCode(429))

        val requestTimeout = verify()
        val tooManyRequests = verify()

        assertEquals(TokenVerification.Unavailable("the controller answered HTTP 408"), requestTimeout)
        assertEquals(TokenVerification.Unavailable("the controller answered HTTP 429"), tooManyRequests)
    }

    @Test
    fun `is unavailable when the controller fails, answers garbage or can't be reached`() {
        controller.enqueue(MockResponse().setResponseCode(503))
        controller.enqueue(MockResponse().setBody("not json {"))
        controller.enqueue(MockResponse().setBody(""))

        val serverError = verify()
        val garbage = verify()
        val empty = verify()
        controller.shutdown()
        val unreachable = verify()

        assertEquals(TokenVerification.Unavailable("the controller answered HTTP 503"), serverError)
        assertIs<TokenVerification.Unavailable>(garbage)
        assertIs<TokenVerification.Unavailable>(empty)
        assertIs<TokenVerification.Unavailable>(unreachable)
    }

    private fun verify(): TokenVerification = runBlocking { verifier.verify(NETWORK_ID, "user-token", SERVERHOST_ID) }

    private fun confirmation(networkId: String, serverhostId: String, valid: Boolean = true): MockResponse =
        MockResponse().setBody("""{"valid":$valid,"network_id":"$networkId","serverhost_id":"$serverhostId"}""")

    private companion object {
        const val NETWORK_ID = "network-1"
        const val SERVERHOST_ID = "serverhost-1"
    }
}
