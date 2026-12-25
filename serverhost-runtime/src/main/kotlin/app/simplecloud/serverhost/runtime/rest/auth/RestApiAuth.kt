package app.simplecloud.serverhost.runtime.rest.auth

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.auth.model.RestApiJwtClaims
import app.simplecloud.serverhost.runtime.rest.auth.model.RestApiJwtPermission
import app.simplecloud.serverhost.runtime.rest.controller.ControllerTokenVerifier
import app.simplecloud.serverhost.runtime.rest.controller.TokenVerification
import io.ktor.http.*
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.apache.logging.log4j.LogManager
import java.util.*

class RestApiAuth(
    private val tokenVerifier: ControllerTokenVerifier,
    private val expectedNetworkId: String,
    private val serverhostId: String,
    installRootId: String,
) {

    private val logger = LogManager.getLogger(RestApiAuth::class.java)
    private val json = Json { ignoreUnknownKeys = true }
    private val fileBrowserPermissionChecker = FileBrowserPermissionChecker(serverhostId, installRootId)

    /**
     * Authenticates a request with [headers]: it must name this serverhost's network in `X-Network-ID` and carry a
     * bearer token that the controller verifies for this network and serverhost. Refuses the request with 401 or 403
     * otherwise, and with 503 if the controller can't verify the token.
     */
    suspend fun authenticate(headers: Headers): AuthenticatedRestApiRequest {
        val networkId = headers[NETWORK_ID_HEADER]?.trim().orEmpty()
        if (networkId.isEmpty()) {
            throw RestApiRequestException("$NETWORK_ID_HEADER header is required", HttpStatusCode.Unauthorized)
        }
        if (networkId != expectedNetworkId) {
            throw RestApiRequestException("Network mismatch", HttpStatusCode.Forbidden)
        }

        val token = bearerToken(headers)
        if (token.isEmpty()) {
            throw RestApiRequestException("Authorization Bearer token is required", HttpStatusCode.Unauthorized)
        }

        val verification = tokenVerifier.verify(networkId, token, serverhostId)
        when (verification) {
            TokenVerification.Verified -> Unit
            is TokenVerification.Rejected -> refuseRejectedToken(verification)
            is TokenVerification.Unavailable -> refuseUnverifiedToken(verification)
        }

        val claims = parseClaims(token)
        return AuthenticatedRestApiRequest(permissionsInNetwork(claims, networkId))
    }

    /** Requires [action] on [target]; refuses the request with 403 otherwise. */
    fun requireFileBrowserPermission(
        request: AuthenticatedRestApiRequest,
        action: RestApiPermissionAction,
        target: FileBrowserPermissionTarget,
    ) {
        if (!fileBrowserPermissionChecker.hasPermission(request.permissions, action, target)) {
            throw RestApiRequestException("Missing permission: filebrowser:${action.value}", HttpStatusCode.Forbidden)
        }
    }

    fun permittedFileBrowserRootIds(
        request: AuthenticatedRestApiRequest,
        action: RestApiPermissionAction,
        rootIds: List<String>,
    ): Set<String> {
        return fileBrowserPermissionChecker.permittedRootIds(request.permissions, action, rootIds)
    }

    private fun refuseRejectedToken(rejected: TokenVerification.Rejected): Nothing {
        logger.debug("File browser token rejected: {}", rejected.reason)
        throw RestApiRequestException("Unauthorized", HttpStatusCode.Unauthorized)
    }

    private fun refuseUnverifiedToken(unavailable: TokenVerification.Unavailable): Nothing {
        logger.warn("Could not verify a file browser token with the controller: {}", unavailable.reason)
        throw RestApiRequestException("The controller could not verify the token", HttpStatusCode.ServiceUnavailable)
    }

    private fun bearerToken(headers: Headers): String {
        val header = headers[HttpHeaders.Authorization]?.trim()
        if (header == null || !header.startsWith(BEARER_PREFIX, ignoreCase = true)) {
            return ""
        }
        return header.substring(BEARER_PREFIX.length).trim()
    }

    // Decodes the JWT payload without checking the token's signature. That is safe because the controller verified
    // this exact token just before, in authenticate.
    private fun parseClaims(token: String): RestApiJwtClaims {
        val payload = token.split(".").getOrNull(1)
            ?: throw RestApiRequestException("Invalid token", HttpStatusCode.Unauthorized)
        val decoded = try {
            Base64.getUrlDecoder().decode(payload)
        } catch (error: IllegalArgumentException) {
            throw RestApiRequestException("Invalid token", HttpStatusCode.Unauthorized, error)
        }
        return try {
            json.decodeFromString<RestApiJwtClaims>(decoded.decodeToString())
        } catch (error: SerializationException) {
            throw RestApiRequestException("Invalid token claims", HttpStatusCode.Unauthorized, error)
        }
    }

    private fun permissionsInNetwork(claims: RestApiJwtClaims, networkId: String): List<RestApiJwtPermission> {
        val organization = claims.organizations.firstOrNull { organization -> organization.networkId == networkId }
        return organization?.permissions.orEmpty()
    }

    companion object {
        private const val BEARER_PREFIX = "Bearer "
        private const val NETWORK_ID_HEADER = "X-Network-ID"
    }
}
