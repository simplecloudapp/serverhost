package app.simplecloud.serverhost.runtime.network

import app.simplecloud.controller.web.apis.NetworksApi
import org.apache.logging.log4j.LogManager
import java.nio.file.Path

// The two startup steps that load who this serverhost is. They are two because the second one sends the network
// credential from the first. Both return null when the serverhost has nothing to run with, and log then that it exits.

private val logger = LogManager.getLogger("app.simplecloud.serverhost.runtime.network.ServerhostIdentityLoading")

/**
 * The network credentials to run with, found and verified by [NetworkCredentialsLoader]; `null` if there are none.
 */
suspend fun loadNetworkCredentials(
    controllerUrl: String,
    networkIdPath: Path,
    networkSecretPath: Path,
    explicitNetworkId: String,
    explicitNetworkSecret: String,
): NetworkCredentials? {
    val networksApi = NetworksApi(basePath = controllerUrl)
    val loader = NetworkCredentialsLoader(
        networksApi,
        networkIdPath,
        networkSecretPath,
        explicitNetworkId,
        explicitNetworkSecret,
    )
    val credentials = loader.load()
    when (credentials) {
        null -> logger.error("No network credentials to run with. Exiting.")
        else -> logger.info("Network ID: ${credentials.networkId}")
    }
    return credentials
}

/**
 * This serverhost in the network of [credentials], with the ID [ServerhostIdLoader] finds and verifies; `null` if
 * there is none.
 */
suspend fun loadServerhostIdentity(
    controllerUrl: String,
    credentials: NetworkCredentials,
    serverhostIdPath: Path,
): ServerhostIdentity? {
    val loader = ServerhostIdLoader(controllerUrl, credentials, serverhostIdPath)
    val serverhostId = loader.load()
    return when (serverhostId) {
        null -> {
            logger.error("No serverhost ID to run with. Exiting.")
            null
        }

        else -> {
            logger.info("Serverhost ID: $serverhostId")
            ServerhostIdentity(credentials, serverhostId)
        }
    }
}
