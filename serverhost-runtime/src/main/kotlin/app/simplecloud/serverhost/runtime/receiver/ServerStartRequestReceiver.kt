package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployment
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import build.buf.gen.simplecloud.controller.v2.StartServerAcknowledgment
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import com.google.protobuf.InvalidProtocolBufferException
import io.nats.client.Dispatcher
import io.nats.client.Message
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager

/**
 * Starts a server when the controller asks this serverhost to. It replies right away whether it accepted the request
 * and then deploys the server on its own scope, so that neither the reply nor the NATS dispatcher waits for the
 * deployment.
 */
class ServerStartRequestReceiver(
    private val networkId: String,
    private val serverHostId: String,
    private val natsSender: NatsSender,
    private val deployments: ServerDeployments,
    deploymentDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val logger = LogManager.getLogger(ServerStartRequestReceiver::class.java)
    private val deploymentScope = CoroutineScope(SupervisorJob() + deploymentDispatcher)

    fun subscribe(dispatcher: Dispatcher) {
        dispatcher.subscribe("$networkId.serverhost.$serverHostId.start") { message ->
            handleStartRequest(message)
        }
    }

    /** Drops the deployments that haven't begun; one already deploying finishes, as deploying blocks. */
    fun stop() {
        deploymentScope.cancel()
    }

    private fun handleStartRequest(message: Message) {
        val receivedAt = System.currentTimeMillis()
        try {
            val startRequest = StartServerRequest.parseFrom(message.data)
            startOrReject(startRequest, message.replyTo, receivedAt)
        } catch (e: InvalidProtocolBufferException) {
            logger.error("Failed to parse start request", e)
            val rejection = rejection(UNKNOWN_SERVER_ID, "Failed to parse request: ${e.message}", receivedAt)
            publishReply(message.replyTo, rejection, "$UNKNOWN_SERVER_ID@$receivedAt")
        }
    }

    private fun startOrReject(startRequest: StartServerRequest, replyTo: String?, receivedAt: Long) {
        val serverId = startRequest.serverId
        val correlationId = "$serverId@$receivedAt"
        logger.info("Received start request for server $serverId (correlation=$correlationId)")
        val alreadyRunning = deployments.get(serverId) != null
        when {
            alreadyRunning -> {
                val rejection = rejection(serverId, "Server with ID $serverId is already running", receivedAt)
                publishReply(replyTo, rejection, correlationId)
            }

            else -> createAndDeploy(startRequest, replyTo, receivedAt, correlationId)
        }
    }

    @Suppress("TooGenericExceptionCaught") // a deployment that can't be created is rejected, whatever the cause
    private fun createAndDeploy(
        startRequest: StartServerRequest,
        replyTo: String?,
        receivedAt: Long,
        correlationId: String,
    ) {
        val serverId = startRequest.serverId
        val deployment = try {
            deployments.create(startRequest)
        } catch (e: Exception) {
            logger.error("Failed to create deployment for server $serverId (correlation=$correlationId)", e)
            val rejection = rejection(serverId, "Failed to create deployment: ${e.message}", receivedAt)
            publishReply(replyTo, rejection, correlationId)
            return
        }
        publishReply(replyTo, acceptance(serverId, receivedAt), correlationId)
        deploymentScope.launch {
            deploy(deployment, startRequest, correlationId)
        }
    }

    private fun deploy(deployment: ServerDeployment, startRequest: StartServerRequest, correlationId: String) {
        val serverId = startRequest.serverId
        logger.info("Deploying server $serverId (correlation=$correlationId)")
        try {
            val deployed = deployment.deploy(startRequest)
            when {
                deployed -> logger.info("Deployed server $serverId (correlation=$correlationId)")

                else -> logger.error(
                    "Failed to deploy server $serverId (correlation=$correlationId); its deployment is cleaned up",
                )
            }
        } catch (e: IllegalStateException) {
            // deploy throws only when the deployment was deployed already, and then leaves it as it is.
            logger.error("Failed to deploy server $serverId (correlation=$correlationId): ${e.message}")
        }
    }

    private fun acceptance(serverId: String, receivedAt: Long): StartServerAcknowledgment =
        StartServerAcknowledgment.newBuilder()
            .setServerId(serverId)
            .setAccepted(true)
            .setErrorMessage("")
            .setTimestamp(receivedAt)
            .build()

    private fun rejection(serverId: String, errorMessage: String, receivedAt: Long): StartServerAcknowledgment =
        StartServerAcknowledgment.newBuilder()
            .setServerId(serverId)
            .setAccepted(false)
            .setErrorMessage(errorMessage)
            .setTimestamp(receivedAt)
            .build()

    private fun publishReply(replyTo: String?, acknowledgment: StartServerAcknowledgment, correlationId: String) {
        val serverId = acknowledgment.serverId
        if (replyTo.isNullOrBlank()) {
            logger.warn(
                "Can't reply to the start request for server $serverId without a reply subject " +
                    "(correlation=$correlationId)",
            )
            return
        }
        try {
            natsSender.publish(replyTo, acknowledgment.toByteArray())
        } catch (e: IllegalStateException) {
            logger.error("Failed to reply to the start request for server $serverId (correlation=$correlationId)", e)
            return
        }
        when {
            acknowledgment.accepted -> logger.info(
                "Accepted the start request for server $serverId (correlation=$correlationId)",
            )

            else -> logger.warn(
                "Rejected the start request for server $serverId (correlation=$correlationId): " +
                    acknowledgment.errorMessage,
            )
        }
    }

    private companion object {
        private const val UNKNOWN_SERVER_ID = "unknown"
    }
}
