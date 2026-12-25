package app.simplecloud.serverhost.runtime.rest.controller

import app.simplecloud.serverhost.runtime.network.isControllerErrorJson
import app.simplecloud.serverhost.runtime.rest.controller.model.VerifyServerhostRequest
import app.simplecloud.serverhost.runtime.rest.controller.model.VerifyServerhostResponse
import com.google.gson.Gson
import com.google.gson.JsonParseException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

/**
 * Asks the controller whether a user's bearer token may use this serverhost. The file browser trusts no token that
 * the controller hasn't confirmed for this network and serverhost.
 *
 * @param client must not add the serverhost's network credential, so that the controller judges the user's token
 * @param ioDispatcher runs the request to the controller; it is a parameter only because detekt's InjectDispatcher
 * rule asks for one, and no caller passes it
 */
class ControllerTokenVerifier(
    private val controllerUrl: String,
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val gson = Gson()
    private val jsonMediaType = "application/json".toMediaType()

    suspend fun verify(networkId: String, token: String, serverhostId: String): TokenVerification {
        val body = gson.toJson(VerifyServerhostRequest(serverhostId)).toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url("${controllerUrl.trimEnd('/')}/v0/serverhosts/verify")
            .header("X-Network-ID", networkId)
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        return withContext(ioDispatcher) { askController(request, networkId, serverhostId) }
    }

    private fun askController(request: Request, networkId: String, serverhostId: String): TokenVerification {
        return try {
            client.newCall(request).execute().use { response -> readAnswer(response, networkId, serverhostId) }
        } catch (error: IOException) {
            TokenVerification.Unavailable("the controller could not be reached: ${error.message}")
        } catch (error: JsonParseException) {
            TokenVerification.Unavailable("the controller's answer could not be read: ${error.message}")
        }
    }

    // A client error means the controller refused the token, for example 401 for an invalid token or 404 for a
    // serverhost the token's network doesn't have. 408 and 429 ask to try again later, and every other failure says
    // nothing about the token either.
    private fun readAnswer(response: Response, networkId: String, serverhostId: String): TokenVerification {
        val status = response.code
        return when {
            response.isSuccessful -> readConfirmation(response, networkId, serverhostId)
            status == NOT_FOUND -> readNotFound(response)
            status in RETRY_LATER_STATUSES -> TokenVerification.Unavailable("the controller answered HTTP $status")
            status in CLIENT_ERRORS -> TokenVerification.Rejected("the controller answered HTTP $status")
            else -> TokenVerification.Unavailable("the controller answered HTTP $status")
        }
    }

    // Only the controller's own error body makes a 404 a refusal; the proxy in front of the controller answers a bare
    // 404 while no controller replica is ready.
    private fun readNotFound(response: Response): TokenVerification {
        val responseBody = response.body?.string().orEmpty()
        val fromController = isControllerErrorJson(responseBody)
        return when {
            fromController -> TokenVerification.Rejected("the controller answered HTTP $NOT_FOUND")
            else -> TokenVerification.Unavailable("the controller answered HTTP $NOT_FOUND without its error body")
        }
    }

    private fun readConfirmation(response: Response, networkId: String, serverhostId: String): TokenVerification {
        val responseBody = response.body?.string().orEmpty()
        val confirmation: VerifyServerhostResponse? = gson.fromJson(responseBody, VerifyServerhostResponse::class.java)
        val valid = confirmation?.valid == true
        val sameServerhost = confirmation?.serverhostId == serverhostId
        val sameNetwork = confirmation?.networkId == networkId
        return when {
            confirmation == null -> TokenVerification.Unavailable("the controller answered without a body")
            valid && sameServerhost && sameNetwork -> TokenVerification.Verified
            else -> TokenVerification.Rejected("the controller did not confirm this serverhost and network")
        }
    }

    private companion object {
        const val NOT_FOUND = 404
        val CLIENT_ERRORS = 400..499
        val RETRY_LATER_STATUSES = setOf(408, 429)
    }
}
