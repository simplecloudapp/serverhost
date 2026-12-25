package app.simplecloud.serverhost.runtime.rest.auth

import app.simplecloud.serverhost.runtime.rest.auth.model.RestApiJwtPermission

/** A request whose token the controller verified, with the token's permissions in this serverhost's network. */
data class AuthenticatedRestApiRequest(
    val permissions: List<RestApiJwtPermission>,
)
