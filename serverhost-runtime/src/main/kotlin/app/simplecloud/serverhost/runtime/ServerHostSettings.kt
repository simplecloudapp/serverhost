package app.simplecloud.serverhost.runtime

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.update.ServerhostRestartSettings
import java.nio.file.Path
import kotlin.time.Duration

/**
 * The settings the serverhost runs with, read from the command line, the environment and `serverhost.properties`.
 * [toString] hides the network secret.
 */
data class ServerHostSettings(
    val networkIdPath: Path,
    val networkSecretPath: Path,
    val serverhostIdPath: Path,
    val sharedPrivateKeyPath: Path,
    val serverHostIp: String,
    val networkId: String,
    val networkSecret: String,
    val controllerUrl: String,
    val natsUrl: String,
    val natsFailoverReconnectAfter: Duration,
    val cachePath: Path,
    val trustedHttpHosts: Set<String>,
    val portRange: IntRange,
    val deploymentType: DeploymentType,
    val multiplexer: String?,
    val restart: ServerhostRestartSettings,
    val fileBrowserHost: String,
    val fileBrowserPort: Int,
    val fileBrowserRoots: List<Path>,
    val serverhostGatewayUrl: String,
) {

    override fun toString(): String =
        "ServerHostSettings(networkIdPath=$networkIdPath, networkSecretPath=$networkSecretPath, " +
            "serverhostIdPath=$serverhostIdPath, sharedPrivateKeyPath=$sharedPrivateKeyPath, " +
            "serverHostIp=$serverHostIp, networkId=$networkId, networkSecret=<hidden>, controllerUrl=$controllerUrl, " +
            "natsUrl=$natsUrl, natsFailoverReconnectAfter=$natsFailoverReconnectAfter, cachePath=$cachePath, " +
            "trustedHttpHosts=$trustedHttpHosts, " +
            "portRange=$portRange, deploymentType=$deploymentType, multiplexer=$multiplexer, " +
            "restart=$restart, fileBrowserHost=$fileBrowserHost, " +
            "fileBrowserPort=$fileBrowserPort, fileBrowserRoots=$fileBrowserRoots, " +
            "serverhostGatewayUrl=$serverhostGatewayUrl)"
}
