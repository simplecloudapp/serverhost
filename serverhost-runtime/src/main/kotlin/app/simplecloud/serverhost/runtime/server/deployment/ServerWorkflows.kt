package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.action.ApplySecretsWorkflow
import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.process.writeHostAndWorkingDirectory
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.deployment.port.DynamicPortRequirementAllocator
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPortAllocator
import app.simplecloud.serverhost.runtime.server.toConfigurationNode
import org.apache.logging.log4j.LogManager
import org.spongepowered.configurate.ConfigurateException
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path

/**
 * A server's start and stop workflows.
 */
internal class ServerWorkflows(
    private val serverId: String,
    private val deploymentType: DeploymentType,
    private val context: ServerDeploymentContext,
    private val portAllocator: ServerPortAllocator,
) {

    /**
     * Builds the deployment information, runs the start workflows on it and applies secrets. Returns the deployment
     * information; throws if a workflow or applying the secrets failed.
     *
     * The information is saved in the deployment cache entry before the start workflows run, so that the stop
     * workflows also run after a start that fails in or after them, and again afterwards with what the start workflows
     * wrote into it, such as the plugins they downloaded. A start that fails before that save, such as a failed port
     * allocation, leaves no entry to run the stop workflows with. Its `start-failed` stays true until the server's
     * process has started and its record is saved ([DeploymentInformationCache.saveStartedProcess]), so that stop
     * workflows can skip steps, such as backups, for a server that never ran.
     *
     * @param serverDirectory where the server will run; it may not exist yet
     */
    @Suppress("TooGenericExceptionCaught") // Throwable: every failure, even an Error, is rethrown after the save
    fun runStartWorkflows(information: StartServerInformation, serverDirectory: Path): ConfigurationNode {
        val deploymentInformation = buildDeploymentInformation(information, serverDirectory)
        context.cache.save(serverId, deploymentInformation)
        try {
            runStartWorkflowsAndApplySecrets(information, deploymentInformation)
        } catch (failure: Throwable) {
            saveAfterFailedStart(deploymentInformation)
            throw failure
        }
        context.cache.save(serverId, deploymentInformation)
        return deploymentInformation
    }

    /**
     * Runs the stop workflows recorded in [deploymentInformation], the server's deployment cache entry. Returns whether
     * they succeeded.
     */
    fun runStopWorkflows(deploymentInformation: ConfigurationNode): Boolean {
        // The entry gets the deployment information right before the start workflows run. It lacks it if the start
        // failed before that, such as in the port allocation, or saving it failed. Checked before the stop workflows
        // are read, because reading them adds an empty `workflows` node to the entry.
        val informationSaved = deploymentInformation.hasChild("workflows")
        return when {
            informationSaved -> runRecordedStopWorkflows(deploymentInformation)

            else -> {
                logger.warn("Not running stop workflows for server $serverId: no deployment information was saved")
                true
            }
        }
    }

    private fun buildDeploymentInformation(
        information: StartServerInformation,
        serverDirectory: Path,
    ): ConfigurationNode {
        val deploymentInformation = information.toConfigurationNode(context.directories.cachePath)
        deploymentInformation.node("templates").set(context.directories.templatesDirectory.toString())
        // Workflows read `server-dir`, `deployment-type` and `nice-id` (from toConfigurationNode).
        deploymentInformation.writeHostAndWorkingDirectory(deploymentType, serverDirectory)

        val software = deploymentInformation.node("software").string.orEmpty()
        val mappedSoftware = context.platformMapper.mapPlatform(software)
        deploymentInformation.node("mapped-software").set(mappedSoftware)
        deploymentInformation.node(START_FAILED).set(true)
        return deploymentInformation
    }

    // The workflows write into deploymentInformation.
    private fun runStartWorkflowsAndApplySecrets(
        information: StartServerInformation,
        deploymentInformation: ConfigurationNode,
    ) {
        val baseConfig = information.startServerRequest.baseConfig()
        val startWorkflowIds = baseConfig.workflows.`when`.startList
        val dynamicPortAllocator = DynamicPortRequirementAllocator { requirements ->
            portAllocator.allocateRequiredDynamicPorts(information, requirements)
        }
        val startResults = context.workflows.executeWorkflowIds(startWorkflowIds, deploymentInformation) {
            it.set("server-start-information", information)
            it.set("plugins", baseConfig.pluginsList.toTypedArray())
            it.set(DynamicPortRequirementAllocator.WORKFLOW_CONTEXT_KEY, dynamicPortAllocator)
            addServerVariables(it, information)
        }
        val startWorkflowsSucceeded = startResults.all { it?.result?.success == true }
        check(startWorkflowsSucceeded) { "Start workflows failed" }

        // The server variables are built again, so that they include the dynamic ports the start workflows allocated.
        val secretsResult = ApplySecretsWorkflow.execute(context.workflows, deploymentInformation) {
            addServerVariables(it, information)
        }
        check(secretsResult.result.success) { "Applying secrets failed" }
    }

    // Saves what the start workflows wrote before the start failed in them or in applying the secrets, such as the
    // plugins they downloaded, for the stop workflows. A save that fails is only logged, so that the start's failure is
    // the one reported.
    private fun saveAfterFailedStart(deploymentInformation: ConfigurationNode) {
        try {
            context.cache.save(serverId, deploymentInformation)
        } catch (exception: ConfigurateException) {
            logger.error(
                "Failed to save the deployment entry of server {} after its start failed; the stop workflows won't " +
                    "see what the start workflows wrote",
                serverId,
                exception,
            )
        }
    }

    // Stop workflows don't get the server's variables in `env` (see addServerVariables): a recovered server has only
    // its cache entry, not the start request they are built from.
    private fun runRecordedStopWorkflows(deploymentInformation: ConfigurationNode): Boolean {
        val stopWorkflowIds = deploymentInformation.node("workflows", "when", "stop").getList(String::class.java)
        return when {
            stopWorkflowIds.isNullOrEmpty() -> {
                logger.info("No stop workflows defined for server $serverId")
                true
            }

            else -> runWorkflows(stopWorkflowIds, deploymentInformation)
        }
    }

    private fun runWorkflows(workflowIds: List<String>, deploymentInformation: ConfigurationNode): Boolean {
        val results = context.workflows.executeWorkflowIds(workflowIds, deploymentInformation)
        return results.all { it?.result?.success == true }
    }

    private companion object {
        private val logger = LogManager.getLogger(ServerWorkflows::class.java)
    }
}
