package app.simplecloud.serverhost.runtime.network

import app.simplecloud.controller.web.infrastructure.ClientError
import app.simplecloud.controller.web.infrastructure.ClientException
import app.simplecloud.controller.web.infrastructure.ServerException
import app.simplecloud.serverhost.runtime.createRetryDelays
import kotlinx.coroutines.delay
import org.apache.logging.log4j.LogManager
import java.io.IOException

/**
 * The controller's answer to whether a network or serverhost is valid. It has no "unreachable" case, because
 * [awaitControllerVerdict] waits for an answer: the startup stops because of a network or serverhost only when the
 * controller rejects it, never because it could not be reached. Which error statuses count as a rejection, each caller
 * of [awaitControllerVerdict] says.
 */
internal enum class ControllerVerdict {
    VALID,
    REJECTED,
}

private val logger = LogManager.getLogger(ControllerVerdict::class.java)

/**
 * Runs [verify] until the controller gives a verdict and returns it: what [verify] returns, or
 * [ControllerVerdict.REJECTED] when the controller refuses the request with one of [rejectedStatuses]. Any other
 * failure is retried: an I/O error, any other status (also one of [RejectedStatuses.onlyWithControllerError] without
 * the controller's error body), or an answer that can't be read. Then it logs the failure and
 * tries again after a delay that starts at one second and doubles up to 30 seconds. It never gives up.
 *
 * @param subject what is verified, for the log, such as "network credentials"
 */
internal suspend fun awaitControllerVerdict(
    subject: String,
    rejectedStatuses: RejectedStatuses,
    verify: () -> ControllerVerdict,
): ControllerVerdict {
    val retryDelays = createRetryDelays()
    while (true) {
        val attempt = tryVerify(subject, rejectedStatuses, verify)
        when (attempt) {
            is VerificationAttempt.Answered -> return attempt.verdict

            is VerificationAttempt.Rejected -> {
                logger.warn("The controller rejected the {} with status {}", subject, attempt.status)
                return ControllerVerdict.REJECTED
            }

            is VerificationAttempt.Retried -> {
                val retryDelay = retryDelays.next()
                logger.warn("{}; retrying in {}", attempt.failure, retryDelay)
                delay(retryDelay)
            }
        }
    }
}

@Suppress("TooGenericExceptionCaught") // the generated client fails on an unreadable answer with any RuntimeException
private fun tryVerify(
    subject: String,
    rejectedStatuses: RejectedStatuses,
    verify: () -> ControllerVerdict,
): VerificationAttempt {
    return try {
        VerificationAttempt.Answered(verify())
    } catch (e: ClientException) {
        decideClientErrorAttempt(subject, rejectedStatuses, e)
    } catch (e: ServerException) {
        retriedAttemptAfterStatus(subject, e.statusCode)
    } catch (e: IOException) {
        VerificationAttempt.Retried("Could not reach the controller to verify the $subject: ${e.message}")
    } catch (e: RuntimeException) {
        // A redirect, or a body that isn't the expected JSON, such as a proxy's error page.
        val failure = "Could not read the controller's answer to the verification of the $subject: ${e.message}"
        VerificationAttempt.Retried(failure)
    }
}

private fun decideClientErrorAttempt(
    subject: String,
    rejectedStatuses: RejectedStatuses,
    error: ClientException,
): VerificationAttempt {
    val rejected = isRejection(error, rejectedStatuses)
    return when {
        rejected -> VerificationAttempt.Rejected(error.statusCode)
        else -> retriedAttemptAfterStatus(subject, error.statusCode)
    }
}

private fun isRejection(error: ClientException, rejectedStatuses: RejectedStatuses): Boolean =
    when (error.statusCode) {
        in rejectedStatuses.always -> true
        in rejectedStatuses.onlyWithControllerError -> hasControllerErrorBody(error)
        else -> false
    }

// Whether the error carries the controller's own error body, not the answer of the proxy in front of it.
private fun hasControllerErrorBody(error: ClientException): Boolean {
    val response = error.response
    val body: String? = when (response) {
        is ClientError<*> -> response.body as? String
        else -> null
    }
    return body != null && isControllerErrorJson(body)
}

private fun retriedAttemptAfterStatus(subject: String, status: Int): VerificationAttempt {
    return VerificationAttempt.Retried("The controller answered status $status to the verification of the $subject")
}
