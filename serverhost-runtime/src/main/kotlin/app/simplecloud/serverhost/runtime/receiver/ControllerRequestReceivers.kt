package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import io.nats.client.Dispatcher
import java.nio.file.Path

/**
 * The receivers of the controller's requests to this serverhost: server starts, manual workflows and restarts. They
 * are created once; subscriptions belong to a NATS connection's dispatcher, so every new connection subscribes them
 * again.
 */
internal class ControllerRequestReceivers(
    identity: ServerhostIdentity,
    natsSender: NatsSender,
    deployments: ServerDeployments,
    manualWorkflowExecutor: ManualWorkflowExecutor,
    cachePath: Path,
    requestRestart: () -> Unit,
) {

    private val start = ServerStartRequestReceiver(
        networkId = identity.networkId,
        serverHostId = identity.serverhostId,
        natsSender = natsSender,
        deployments = deployments,
    )
    private val manualWorkflow = ManualWorkflowRequestReceiver(
        cachePath = cachePath,
        networkId = identity.networkId,
        serverHostId = identity.serverhostId,
        natsSender = natsSender,
        executor = manualWorkflowExecutor,
    )
    private val restart = ServerhostRestartRequestReceiver(
        networkId = identity.networkId,
        serverHostId = identity.serverhostId,
        natsSender = natsSender,
        requestRestart = requestRestart,
    )

    fun subscribe(dispatcher: Dispatcher) {
        start.subscribe(dispatcher)
        manualWorkflow.subscribe(dispatcher)
        restart.subscribe(dispatcher)
    }

    /**
     * Drops the server deployments that haven't begun and the manual workflows that haven't started; a deployment
     * already deploying and a running workflow finish.
     */
    fun stop() {
        start.stop()
        manualWorkflow.stop()
    }
}
