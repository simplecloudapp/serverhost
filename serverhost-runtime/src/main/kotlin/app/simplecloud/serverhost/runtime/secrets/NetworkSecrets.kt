package app.simplecloud.serverhost.runtime.secrets

import app.simplecloud.controller.web.apis.EnvironmentVariablesApi
import app.simplecloud.controller.web.apis.SecretsApi
import app.simplecloud.serverhost.runtime.minecraft.VelocitySecretProvisioner
import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.network.createControllerHttpClient
import app.simplecloud.serverhost.runtime.secrets.controller.GeneratedControllerEnvironmentVariablesGateway
import app.simplecloud.serverhost.runtime.secrets.controller.GeneratedControllerSecretsGateway
import app.simplecloud.serverhost.runtime.secrets.controller.GeneratedControllerSharedKeyGateway
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyManager
import app.simplecloud.serverhost.runtime.secrets.sharedkey.SharedKeyPeerSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import java.nio.file.Path

/**
 * The network's secrets, environment variables and shared key, wired once at startup.
 * Workflows read the secrets and environment variables; the Velocity forwarding secret and the peer sync need the
 * shared key.
 */
internal class NetworkSecrets private constructor(
    private val identity: ServerhostIdentity,
    private val sharedKeyManager: SharedKeyManager,
    val secretsProvider: NetworkSecretsProvider,
    val environmentVariablesProvider: NetworkEnvironmentVariablesProvider,
    private val velocitySecretProvisioner: VelocitySecretProvisioner,
) {

    /** Creates the Velocity forwarding secret if the network has none, and makes workflows see a new one. */
    suspend fun ensureVelocitySecret() {
        val available = velocitySecretProvisioner.createIfMissing()
        if (available) {
            secretsProvider.invalidate()
        }
    }

    /**
     * Starts the peer sync of the shared key over [natsSender]. The Velocity secret can only be created once this
     * serverhost has the shared key, so each synchronization ensures it again, in [scope].
     */
    fun startPeerSync(natsSender: NatsSender, scope: CoroutineScope): SharedKeyPeerSync {
        val sharedKeyPeerSync = SharedKeyPeerSync(
            networkId = identity.networkId,
            serverhostId = identity.serverhostId,
            natsSender = natsSender,
            sharedKeyManager = sharedKeyManager,
        )
        sharedKeyPeerSync.onSynchronized {
            scope.launch { ensureVelocitySecret() }
        }
        sharedKeyPeerSync.start()
        return sharedKeyPeerSync
    }

    companion object {
        private val logger = LogManager.getLogger(NetworkSecrets::class.java)

        /**
         * Synchronizes the shared key in [sharedPrivateKeyPath] with the controller at [controllerUrl] and wires the
         * secrets around it. A failed synchronization is retried in the background.
         */
        suspend fun synchronize(
            controllerUrl: String,
            identity: ServerhostIdentity,
            sharedPrivateKeyPath: Path,
        ): NetworkSecrets {
            val controllerClient = createControllerHttpClient(identity.credentials)
            val secretsApi = SecretsApi(basePath = controllerUrl, client = controllerClient)
            val sharedKeyGateway = GeneratedControllerSharedKeyGateway(secretsApi, identity.networkId)
            val sharedKeyManager = SharedKeyManager.load(sharedKeyGateway, sharedPrivateKeyPath)
            val sharedKeyStatus = sharedKeyManager.synchronizeWithController(identity.serverhostId)
            if (sharedKeyStatus == SharedKeyManager.Status.CONTROLLER_SYNC_PENDING) {
                logger.warn(
                    "Shared key synchronization failed; background recovery will retry while the serverhost is running",
                )
            }

            val secretsGateway = GeneratedControllerSecretsGateway(secretsApi, identity.networkId)
            val environmentVariablesGateway = GeneratedControllerEnvironmentVariablesGateway(
                environmentVariablesApi = EnvironmentVariablesApi(basePath = controllerUrl, client = controllerClient),
                networkId = identity.networkId,
            )
            return NetworkSecrets(
                identity = identity,
                sharedKeyManager = sharedKeyManager,
                secretsProvider = NetworkSecretsProvider(secretsGateway, sharedKeyManager, identity.networkId),
                environmentVariablesProvider = NetworkEnvironmentVariablesProvider(
                    identity.networkId,
                    environmentVariablesGateway,
                ),
                velocitySecretProvisioner = VelocitySecretProvisioner(
                    secretsGateway,
                    sharedKeyManager,
                    identity.networkId,
                ),
            )
        }
    }
}
