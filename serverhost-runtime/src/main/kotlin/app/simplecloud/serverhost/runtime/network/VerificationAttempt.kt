package app.simplecloud.serverhost.runtime.network

/**
 * One call of a verification in [awaitControllerVerdict]: what the verification returned, a rejection of the request,
 * or why it is retried.
 */
internal sealed interface VerificationAttempt {
    data class Answered(val verdict: ControllerVerdict) : VerificationAttempt

    /** The controller refused the request with [status], which counts as a rejection. */
    data class Rejected(val status: Int) : VerificationAttempt

    /** [failure] is the log text for why it is retried, without the retry delay. */
    data class Retried(val failure: String) : VerificationAttempt
}
