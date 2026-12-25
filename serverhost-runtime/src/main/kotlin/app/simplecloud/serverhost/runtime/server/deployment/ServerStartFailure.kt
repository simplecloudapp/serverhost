package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.process.LaunchFailure

/**
 * A server could not be started for a reason only servers have, before any process was started. [reason] is reported
 * in the stopped event, like [LaunchFailure.reason].
 */
class ServerStartFailure(
    val reason: String,
    message: String,
    cause: Throwable,
) : RuntimeException(message, cause) {

    companion object {
        const val PORT_ALLOCATION_FAILED = "PORT_ALLOCATION_FAILED"
        const val PREPARE_FAILED = "PREPARE_FAILED"

        /**
         * Determines the reason the stopped event reports for a failed start: the reason [failure] carries, or
         * [LaunchFailure.FAILED_TO_START] for any other failure.
         */
        fun determineReason(failure: Throwable): String = when (failure) {
            is ServerStartFailure -> failure.reason
            is LaunchFailure -> failure.reason
            else -> LaunchFailure.FAILED_TO_START
        }
    }
}
