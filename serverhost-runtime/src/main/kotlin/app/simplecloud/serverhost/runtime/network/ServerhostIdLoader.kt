package app.simplecloud.serverhost.runtime.network

import app.simplecloud.controller.web.apis.ServerhostsApi
import app.simplecloud.controller.web.infrastructure.ApiClient
import app.simplecloud.controller.web.models.ModelsVerifyServerhostRequest
import okhttp3.OkHttpClient
import org.apache.logging.log4j.LogManager
import java.nio.file.Path

/**
 * Finds this serverhost's ID in the network of [credentials] at startup: the one `sc setup` stored in a file, checked
 * with the controller. It never registers a serverhost and never changes the file.
 *
 * @param baseHttpClient the client whose connections and settings the controller requests use; they add the network
 * credential of [credentials]
 */
class ServerhostIdLoader(
    controllerUrl: String,
    private val credentials: NetworkCredentials,
    private val serverhostIdPath: Path,
    baseHttpClient: OkHttpClient = ApiClient.defaultClient,
) {

    private val controllerClient = createControllerHttpClient(credentials, baseHttpClient)
    private val serverhostsApi = ServerhostsApi(basePath = controllerUrl, client = controllerClient)

    /**
     * Returns the serverhost ID to run with, or null if none is stored, its file can't be read or the controller
     * rejects it; the reason is logged. Waits while the controller can't be reached.
     */
    suspend fun load(): String? {
        return try {
            readAndVerify()
        } catch (exception: UnreadableStoredValueException) {
            reportUnreadableFile(exception)
        }
    }

    private suspend fun readAndVerify(): String? {
        val storedId = readStoredValue(serverhostIdPath)
        return when (storedId) {
            null -> reportMissingId()
            else -> verifyStoredId(storedId)
        }
    }

    private fun reportUnreadableFile(exception: UnreadableStoredValueException): String? {
        logger.error(exception.message)
        return null
    }

    private fun reportMissingId(): String? {
        logger.error("No serverhost ID is stored in {}; run `sc setup` to set up this serverhost", serverhostIdPath)
        return null
    }

    private suspend fun verifyStoredId(storedId: String): String? {
        val request = ModelsVerifyServerhostRequest(serverhostId = storedId)
        val verdict = awaitControllerVerdict("serverhost ID", REJECTED_STATUSES) { requestVerification(request) }
        return when (verdict) {
            ControllerVerdict.VALID -> {
                logger.info("Using the stored serverhost ID")
                storedId
            }

            ControllerVerdict.REJECTED -> {
                logger.error(
                    "The controller rejected the serverhost ID stored in {}; run `sc setup` to set up this serverhost",
                    serverhostIdPath,
                )
                null
            }
        }
    }

    private fun requestVerification(request: ModelsVerifyServerhostRequest): ControllerVerdict {
        val response = serverhostsApi.verifyServerhost(credentials.networkId, request)
        return when (response.valid) {
            true -> ControllerVerdict.VALID
            else -> ControllerVerdict.REJECTED
        }
    }

    private companion object {
        private val logger = LogManager.getLogger(ServerhostIdLoader::class.java)

        // The verify endpoint answers 400 for an ID it can't use, 401 for a network credential it doesn't accept and
        // 404, with its JSON error, for an ID it doesn't know in this network. Any other status, such as a 5xx when it
        // couldn't check them, is retried.
        private val REJECTED_STATUSES = RejectedStatuses(always = setOf(400, 401), onlyWithControllerError = setOf(404))
    }
}
