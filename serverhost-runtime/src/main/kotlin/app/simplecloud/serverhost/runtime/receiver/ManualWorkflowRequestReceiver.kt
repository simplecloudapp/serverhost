package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.DeploymentInformationCache
import app.simplecloud.serverhost.runtime.server.deployment.StartServerInformation
import app.simplecloud.serverhost.runtime.server.deployment.addServerVariables
import app.simplecloud.serverhost.runtime.server.deployment.port.readDynamicPorts
import app.simplecloud.serverhost.runtime.server.toConfigurationNode
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutionResult
import build.buf.gen.simplecloud.controller.v2.ExecuteManualWorkflowAcknowledgment
import build.buf.gen.simplecloud.controller.v2.ExecuteManualWorkflowRequest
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
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path

/**
 * Runs a workflow on one of this serverhost's servers when the controller asks for it (a manual workflow), and replies
 * whether it was accepted and succeeded. Workflows run one at a time on the receiver's own scope, so that a long
 * workflow doesn't hold up the other requests the NATS dispatcher delivers.
 *
 * @param workflowDispatcher runs the requests; it must run one at a time, because nothing else keeps two manual
 * workflows from working on the same server's directory at once
 */
class ManualWorkflowRequestReceiver(
    private val cachePath: Path,
    private val networkId: String,
    private val serverHostId: String,
    private val natsSender: NatsSender,
    private val executor: ManualWorkflowExecutor,
    workflowDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) {

    private val logger = LogManager.getLogger(ManualWorkflowRequestReceiver::class.java)
    private val workflowScope = CoroutineScope(SupervisorJob() + workflowDispatcher)

    fun subscribe(dispatcher: Dispatcher) {
        dispatcher.subscribe("$networkId.serverhost.$serverHostId.workflow.manual") { message ->
            workflowScope.launch { handleRequest(message) }
        }
    }

    /** Cancels the requests that haven't started yet; a running workflow finishes. */
    fun stop() {
        workflowScope.cancel()
    }

    private fun handleRequest(message: Message) {
        val startedAt = System.currentTimeMillis()
        val outcome = try {
            val request = ExecuteManualWorkflowRequest.parseFrom(message.data)
            runOrReject(request, startedAt)
        } catch (e: InvalidProtocolBufferException) {
            Outcome.rejected(UNKNOWN, UNKNOWN, "Failed to parse request: ${e.message}", elapsedSince(startedAt))
        }
        publishAcknowledgment(message.replyTo, outcome, startedAt)
    }

    private fun runOrReject(request: ExecuteManualWorkflowRequest, startedAt: Long): Outcome {
        val problem = findRequestProblem(request)
        return when (problem) {
            null -> resolveConfigAndRun(request, startedAt)

            else -> Outcome.rejected(
                request.serverId.ifBlank { UNKNOWN },
                request.workflowId.ifBlank { UNKNOWN },
                problem,
                elapsedSince(startedAt),
            )
        }
    }

    private fun resolveConfigAndRun(request: ExecuteManualWorkflowRequest, startedAt: Long): Outcome {
        val serverId = request.serverId.trim()
        val workflowId = request.workflowId.trim()
        logger.info("Starting manual workflow $workflowId for server $serverId")
        val startServerRequest = request.startServerRequest
        val runtimeConfig = readCachedRuntimeConfig(serverId) ?: buildRuntimeConfig(serverId, startServerRequest)
        return when (runtimeConfig) {
            null -> Outcome.rejected(
                serverId,
                workflowId,
                "Failed to resolve runtime configuration for server $serverId",
                elapsedSince(startedAt),
            )

            else -> {
                val run = WorkflowRun(serverId, workflowId, startServerRequest, runtimeConfig)
                runWorkflow(run, startedAt)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // whatever the workflow throws is reported to the controller as a failure
    private fun runWorkflow(run: WorkflowRun, startedAt: Long): Outcome {
        val serverPort = run.runtimeConfig.node("port").int
        if (serverPort <= 0) {
            logger.warn("Runtime configuration for server ${run.serverId} has no valid port; passing $serverPort on")
        }
        return try {
            val result = executor.execute(run.workflowId, run.runtimeConfig) { context ->
                initializeContext(context, run, serverPort)
            }
            Outcome.of(run, result, elapsedSince(startedAt))
        } catch (e: Exception) {
            logger.error("Manual workflow ${run.workflowId} failed for server ${run.serverId}", e)
            val errorMessage = "Failed to execute workflow: ${e.message ?: "unknown error"}"
            Outcome.failed(run, errorMessage, elapsedSince(startedAt))
        }
    }

    private fun initializeContext(context: WorkflowContext, run: WorkflowRun, serverPort: Int) {
        val dynamicPorts = run.runtimeConfig.readDynamicPorts()
        val startServerInformation = StartServerInformation(run.startServerRequest, serverPort, dynamicPorts)
        val baseConfig = run.startServerRequest.baseConfig()
        val plugins = baseConfig.pluginsList.toTypedArray()
        context.set("server-start-information", startServerInformation)
        context.set("plugins", plugins)
        addServerVariables(context, startServerInformation)
    }

    @Suppress("TooGenericExceptionCaught") // an unreadable cache entry falls back to the request
    private fun readCachedRuntimeConfig(serverId: String): ConfigurationNode? {
        val cached = try {
            DeploymentInformationCache(cachePath).get(serverId)
        } catch (e: Exception) {
            logger.warn("Failed to load runtime configuration from cache for server $serverId", e)
            return null
        }
        return when {
            cached.hasChild("server-id") -> {
                logger.info("Using cached runtime configuration for server $serverId")
                cached
            }

            else -> {
                logger.warn("Cached runtime configuration for server $serverId is incomplete, falling back to request")
                null
            }
        }
    }

    // Returns null when the request can't be turned into a runtime configuration.
    @Suppress("TooGenericExceptionCaught") // whatever fails, the request is rejected
    private fun buildRuntimeConfig(serverId: String, startServerRequest: StartServerRequest): ConfigurationNode? {
        return try {
            val runtimeConfig = startServerRequest.toConfigurationNode(cachePath)
            logger.info("Using runtime configuration from start_server_request for server $serverId")
            runtimeConfig
        } catch (e: Exception) {
            logger.error("Failed to build runtime configuration from start_server_request for server $serverId", e)
            null
        }
    }

    private fun publishAcknowledgment(replyTo: String?, outcome: Outcome, startedAt: Long) {
        val description = "server ${outcome.serverId} and workflow ${outcome.workflowId}"
        if (replyTo.isNullOrBlank()) {
            logger.warn("Can't send the manual workflow acknowledgment for $description without a reply subject")
            return
        }
        val acknowledgment = ExecuteManualWorkflowAcknowledgment.newBuilder()
            .setServerId(outcome.serverId)
            .setWorkflowId(outcome.workflowId)
            .setAccepted(outcome.accepted)
            .setSuccess(outcome.success)
            .setErrorMessage(outcome.errorMessage)
            .setTimestamp(startedAt)
            .setDurationMs(outcome.durationMs.coerceAtLeast(0))
            .build()
        try {
            natsSender.publish(replyTo, acknowledgment.toByteArray())
            logger.info(
                "Sent manual workflow acknowledgment for $description " +
                    "(accepted=${outcome.accepted}, success=${outcome.success})",
            )
        } catch (e: IllegalStateException) {
            logger.error("Failed to send manual workflow acknowledgment for $description", e)
        }
    }

    /** A valid request with its runtime configuration, ready to run. */
    private data class WorkflowRun(
        val serverId: String,
        val workflowId: String,
        val startServerRequest: StartServerRequest,
        val runtimeConfig: ConfigurationNode,
    )

    /** What the receiver replies to a request; decided once per request, then published. */
    private data class Outcome(
        val serverId: String,
        val workflowId: String,
        val accepted: Boolean,
        val success: Boolean,
        val errorMessage: String,
        val durationMs: Long,
    ) {
        companion object {
            fun rejected(serverId: String, workflowId: String, errorMessage: String, durationMs: Long): Outcome =
                Outcome(serverId, workflowId, accepted = false, success = false, errorMessage, durationMs)

            fun failed(run: WorkflowRun, errorMessage: String, durationMs: Long): Outcome =
                Outcome(run.serverId, run.workflowId, accepted = true, success = false, errorMessage, durationMs)

            /**
             * The outcome of [run], which ended with [result] ([elapsedMs] after the request started running), or found
             * no workflow if [result] is null.
             */
            fun of(run: WorkflowRun, result: WorkflowExecutionResult?, elapsedMs: Long): Outcome {
                return when {
                    result == null -> failed(run, "Workflow not found: ${run.workflowId}", elapsedMs)

                    !result.result.success -> failed(
                        run,
                        result.result.errorMessage ?: "Workflow execution failed",
                        result.durationMs,
                    )

                    else -> Outcome(
                        run.serverId,
                        run.workflowId,
                        accepted = true,
                        success = true,
                        "",
                        result.durationMs,
                    )
                }
            }
        }
    }

    private companion object {
        private const val UNKNOWN = "unknown"
    }
}

// Returns what is wrong with the request, or null if nothing is.
private fun findRequestProblem(request: ExecuteManualWorkflowRequest): String? {
    val serverId = request.serverId.trim()
    val nestedServerId = request.startServerRequest.serverId.trim()
    return when {
        serverId.isBlank() -> "Missing required field: server_id"

        request.workflowId.isBlank() -> "Missing required field: workflow_id"

        !request.hasStartServerRequest() -> "Missing required field: start_server_request"

        nestedServerId.isBlank() -> "Missing required field: start_server_request.server_id"

        nestedServerId != serverId ->
            "server_id '$serverId' does not match start_server_request.server_id '$nestedServerId'"

        else -> null
    }
}

private fun elapsedSince(startMillis: Long): Long = System.currentTimeMillis() - startMillis
