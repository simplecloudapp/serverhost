package app.simplecloud.serverhost.runtime.network

import app.simplecloud.controller.web.apis.NetworksApi
import app.simplecloud.controller.web.models.ModelsVerifyNetworkRequest
import org.apache.logging.log4j.LogManager
import java.nio.file.Path

/**
 * Finds the network this serverhost belongs to at startup: the credentials given by flags, the environment or
 * `serverhost.properties`, or those `sc setup` stored in files, checked with the controller. It never registers a
 * network and never changes the files.
 */
class NetworkCredentialsLoader(
    private val networksApi: NetworksApi,
    private val networkIdPath: Path,
    private val networkSecretPath: Path,
    private val explicitNetworkId: String,
    private val explicitNetworkSecret: String,
) {

    /**
     * Returns the credentials to run with, or null if they are missing, incomplete, unreadable or rejected by the
     * controller; the reason is logged. Waits while the controller can't be reached.
     */
    suspend fun load(): NetworkCredentials? {
        return try {
            readAndVerify()
        } catch (exception: UnreadableStoredValueException) {
            reportUnreadableFile(exception)
        }
    }

    private suspend fun readAndVerify(): NetworkCredentials? {
        val idGiven = explicitNetworkId.isNotEmpty()
        val secretGiven = explicitNetworkSecret.isNotEmpty()
        val credentials = readConfiguredCredentials()
        return when {
            credentials == null && (idGiven || secretGiven) -> reportIncompleteExplicitCredentials()
            credentials == null -> reportMissingCredentials()
            else -> verify(credentials, describeSources(idGiven, secretGiven))
        }
    }

    // Names where each of the two values comes from, also when one is given and the other stored.
    private fun describeSources(idGiven: Boolean, secretGiven: Boolean): CredentialSources = when {
        idGiven && secretGiven -> CredentialSources(EXPLICIT_ORIGIN, EXPLICIT_CREDENTIALS_REMEDY)
        idGiven -> describeMixedSources(GIVEN_NETWORK_ID, "secret", networkSecretPath)
        secretGiven -> describeMixedSources(GIVEN_NETWORK_SECRET, "ID", networkIdPath)
        else -> CredentialSources("stored in $networkIdPath and $networkSecretPath", STORED_CREDENTIALS_REMEDY)
    }

    private fun describeMixedSources(given: GivenValue, storedName: String, storedPath: Path): CredentialSources {
        val origin = "with the network $storedName stored in $storedPath and the network ${given.name} given by a " +
            "flag, the environment or serverhost.properties"
        val remedy = "check ${given.variable} in the environment and in serverhost.properties or the ${given.flag} " +
            "flag, and the network $storedName stored in $storedPath"
        return CredentialSources(origin, remedy)
    }

    // Each value comes from its flag, environment variable or serverhost.properties entry if set, otherwise from its
    // file.
    private fun readConfiguredCredentials(): NetworkCredentials? {
        val networkId = explicitNetworkId.ifEmpty { readStoredValue(networkIdPath) }
        val networkSecret = explicitNetworkSecret.ifEmpty { readStoredValue(networkSecretPath) }
        return when {
            networkId == null || networkSecret == null -> null
            else -> NetworkCredentials(networkId, networkSecret)
        }
    }

    private fun reportUnreadableFile(exception: UnreadableStoredValueException): NetworkCredentials? {
        logger.error(exception.message)
        return null
    }

    private fun reportIncompleteExplicitCredentials(): NetworkCredentials? {
        logger.error(
            "Only one of the network ID and secret is given by a flag, the environment or serverhost.properties, and " +
                "the other is not stored either; give both, or run `sc setup` to set up this serverhost",
        )
        return null
    }

    private fun reportMissingCredentials(): NetworkCredentials? {
        logger.error(
            "No network credentials are stored in {} and {}; run `sc setup` to set up this serverhost",
            networkIdPath,
            networkSecretPath,
        )
        return null
    }

    private suspend fun verify(credentials: NetworkCredentials, sources: CredentialSources): NetworkCredentials? {
        val request = ModelsVerifyNetworkRequest(
            networkId = credentials.networkId,
            networkPassword = credentials.networkSecret,
        )
        val verdict = awaitControllerVerdict("network credentials", REJECTED_STATUSES) { requestVerification(request) }
        return when (verdict) {
            ControllerVerdict.VALID -> {
                logger.info("Using the network credentials {}", sources.origin)
                credentials
            }

            ControllerVerdict.REJECTED -> {
                logger.error("The controller rejected the network credentials {}; {}", sources.origin, sources.remedy)
                null
            }
        }
    }

    private fun requestVerification(request: ModelsVerifyNetworkRequest): ControllerVerdict {
        val response = networksApi.verifyNetwork(request)
        return when (response.valid) {
            true -> ControllerVerdict.VALID
            else -> ControllerVerdict.REJECTED
        }
    }

    /** For the log: where the credentials come from, and what to check if the controller rejects them. */
    private data class CredentialSources(val origin: String, val remedy: String)

    /** A credential value given by a flag, the environment or serverhost.properties, by its names there. */
    private data class GivenValue(val name: String, val variable: String, val flag: String)

    private companion object {
        private val logger = LogManager.getLogger(NetworkCredentialsLoader::class.java)

        // The verify endpoint answers 400 for an ID or secret it can't use and 401 for credentials it doesn't accept.
        // Any other status, such as a 5xx when it couldn't check them, is retried.
        private val REJECTED_STATUSES = RejectedStatuses(always = setOf(400, 401))

        private val GIVEN_NETWORK_ID = GivenValue("ID", "NETWORK_ID", "--network-id")
        private val GIVEN_NETWORK_SECRET = GivenValue("secret", "NETWORK_SECRET", "--network-secret")

        private const val STORED_CREDENTIALS_REMEDY = "run `sc setup` to set up this serverhost"

        // serverhost.properties is read by the environment variables' names (see ServerHostPropertiesBootstrap).
        private const val EXPLICIT_ORIGIN = "given by flags, the environment or serverhost.properties"

        // `sc setup` only writes the files, so running it again doesn't change what the flags, variables or
        // serverhost.properties give.
        private const val EXPLICIT_CREDENTIALS_REMEDY =
            "check NETWORK_ID and NETWORK_SECRET in the environment and in serverhost.properties, or the " +
                "--network-id and --network-secret flags; they override the files `sc setup` writes"
    }
}
