package app.simplecloud.serverhost.runtime.rest

import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.rest.controller.ControllerTokenVerifier
import app.simplecloud.serverhost.runtime.rest.filebrowser.api.FileBrowserHttpServer
import app.simplecloud.serverhost.runtime.rest.gateway.ServerhostGatewayTunnelClient
import app.simplecloud.serverhost.runtime.rest.gateway.gatewayTunnelHttpClient
import app.simplecloud.serverhost.runtime.rest.gateway.localFileBrowserHttpClient
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.server.deployment.ServerDirectories
import okhttp3.OkHttpClient
import org.apache.logging.log4j.LogManager
import java.nio.file.Path

/**
 * The file browser REST API on [host]:[port], and the tunnel through which the serverhost gateway at [gatewayUrl]
 * forwards requests to it. The tunnel runs only alongside the file browser, and the serverhost runs on without
 * either.
 */
internal class FileBrowserWithTunnel(
    private val host: String,
    private val port: Int,
    private val roots: List<Path>,
    private val cachePath: Path,
    private val controllerUrl: String,
    private val gatewayUrl: String,
) {

    private val logger = LogManager.getLogger(FileBrowserWithTunnel::class.java)

    /** Starts the file browser and then, if it runs and a gateway URL is configured, the tunnel. */
    fun start(
        identity: ServerhostIdentity,
        deployments: ServerDeployments,
        serverDirectories: ServerDirectories,
        secretFileAccessCoordinator: SecretFileAccessCoordinator,
    ) {
        val fileBrowserStarted = startFileBrowser(identity, deployments, serverDirectories, secretFileAccessCoordinator)
        startGatewayTunnel(identity, fileBrowserStarted)
    }

    // Returns whether the file browser REST API runs.
    @Suppress("TooGenericExceptionCaught") // whatever fails, the serverhost runs on without the file browser
    private fun startFileBrowser(
        identity: ServerhostIdentity,
        deployments: ServerDeployments,
        serverDirectories: ServerDirectories,
        secretFileAccessCoordinator: SecretFileAccessCoordinator,
    ): Boolean {
        // The file browser checks a user's bearer token with the controller. This client adds no network credential,
        // so that the controller judges the user's token, not the serverhost's credential.
        val unauthenticatedControllerClient = OkHttpClient()
        return try {
            val fileBrowser = FileBrowserHttpServer(
                host = host,
                port = port,
                roots = roots,
                cachePath = cachePath,
                tokenVerifier = ControllerTokenVerifier(controllerUrl, unauthenticatedControllerClient),
                networkId = identity.networkId,
                serverhostId = identity.serverhostId,
                deployments = deployments,
                serverDirectories = serverDirectories,
                secretFileAccessCoordinator = secretFileAccessCoordinator,
            )
            fileBrowser.start()
        } catch (error: Exception) {
            logger.error(
                "File browser REST API failed to start on {}:{}; continuing without file browser",
                host,
                port,
                error,
            )
            false
        }
    }

    private fun startGatewayTunnel(identity: ServerhostIdentity, fileBrowserStarted: Boolean) {
        when {
            gatewayUrl.isBlank() ->
                logger.info("Serverhost gateway tunnel disabled: no gateway URL is configured")

            !fileBrowserStarted ->
                logger.info("Serverhost gateway tunnel not started: the file browser REST API is not running")

            else -> createGatewayTunnel(identity).start()
        }
    }

    private fun createGatewayTunnel(identity: ServerhostIdentity): ServerhostGatewayTunnelClient {
        val fileBrowserHost = resolveLoopbackHost(host)
        val fileBrowserUrl = "http://$fileBrowserHost:$port"
        return ServerhostGatewayTunnelClient(
            gatewayUrl = gatewayUrl,
            localBaseUrl = fileBrowserUrl,
            networkId = identity.networkId,
            networkSecret = identity.credentials.networkSecret,
            serverhostId = identity.serverhostId,
            gatewayClient = gatewayTunnelHttpClient(),
            localClient = localFileBrowserHttpClient(),
        )
    }

    // A file browser bound to every interface is reached through the loopback address.
    private fun resolveLoopbackHost(bindHost: String): String =
        when (bindHost) {
            "0.0.0.0", "::", "" -> "127.0.0.1"
            else -> bindHost
        }
}
