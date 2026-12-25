package app.simplecloud.serverhost.runtime.network

/**
 * The error statuses with which the controller rejects what a verification checks. A status in [always] is a rejection
 * whatever the body. A status in [onlyWithControllerError] is one only when the body is the controller's own JSON
 * error, `{"error": "<message>"}` (`respondWithError` in the controller): a proxy in front of the controller answers
 * such a status too, as Traefik answers 404 while no controller replica is ready, and that answer is retried.
 */
internal data class RejectedStatuses(
    val always: Set<Int>,
    val onlyWithControllerError: Set<Int> = emptySet(),
)
