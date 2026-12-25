package app.simplecloud.serverhost.runtime.rest.controller

/**
 * What [ControllerTokenVerifier] found out about a token. It tells a token the controller refused apart from a
 * controller that couldn't answer, so that a user with a valid token isn't told the token is wrong.
 */
sealed interface TokenVerification {

    /** The controller confirmed the token for this network and serverhost. */
    data object Verified : TokenVerification

    /** The controller refused the token, or confirmed it for another network or serverhost. */
    data class Rejected(val reason: String) : TokenVerification

    /** The controller couldn't be asked or gave no usable answer. */
    data class Unavailable(val reason: String) : TokenVerification
}
