package app.simplecloud.serverhost.runtime.process

/**
 * A process could not be started. [reason] is a short code such as [FAILED_TO_START] that callers can report.
 */
class LaunchFailure(
    val reason: String,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {

    companion object {
        const val FAILED_TO_START = "FAILED_TO_START"
        const val IMAGE_NOT_AVAILABLE = "IMAGE_NOT_AVAILABLE"
    }
}
