package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.secrets.files.SecretExpressionSource
import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.niceId
import app.simplecloud.serverhost.workflows.executor.WorkflowContext

/**
 * The environment variables that describe a server, such as its group, port and properties: its environment without
 * the NATS and controller URLs and the network credentials. Its start and manual workflows and its files also read
 * them as `{{ env.<KEY> }}` (see [addServerVariables]); the network ID is there for every workflow, through
 * [app.simplecloud.serverhost.runtime.secrets.NetworkEnvironmentVariablesProvider].
 */
internal fun buildServerVariables(information: StartServerInformation): Map<String, String> {
    val request = information.startServerRequest
    val baseConfig = request.baseConfig()
    return buildMap {
        // The display name is empty when the network has none. Controllers
        // older than these fields send both empty.
        if (request.networkDisplayName.isNotEmpty()) {
            put("SIMPLECLOUD_NETWORK_DISPLAY_NAME", request.networkDisplayName)
        }
        if (request.networkSlug.isNotEmpty()) {
            put("SIMPLECLOUD_NETWORK_SLUG", request.networkSlug)
        }
        put("SIMPLECLOUD_UNIQUE_ID", request.serverId)
        // The placeholders plugin calls this the server name: `%simplecloud_server_name%`.
        put("SIMPLECLOUD_SERVER_NAME", request.niceId)
        put("SIMPLECLOUD_PORT", information.port.toString())
        put("SIMPLECLOUD_GROUP", baseConfig.name)
        put("SIMPLECLOUD_NUMERICAL_ID", request.numericalId.toString())
        put("SIMPLECLOUD_TYPE", baseConfig.type.toString())
        put("SIMPLECLOUD_MIN_MEMORY", baseConfig.minMemory.toString())
        put("SIMPLECLOUD_MAX_MEMORY", baseConfig.maxMemory.toString())
        put("SIMPLECLOUD_MAX_PLAYERS", baseConfig.maxPlayers.toString())
        for ((key, value) in information.resolvedProperties) {
            put("SIMPLECLOUD_$key", value)
        }
    }
}

/**
 * Adds the variables of the server [information] describes ([buildServerVariables]) to the network's environment
 * variables in [context], so that the workflow and the server's files read them as `{{ env.<KEY> }}`, such as
 * `{{ env.SIMPLECLOUD_GROUP }}`. They replace a network variable of the same name, so that each holds the value the
 * server's own environment has. The values are those of the moment this is called: a dynamic port allocated later is
 * only added by the next call.
 */
internal fun addServerVariables(context: WorkflowContext, information: StartServerInformation) {
    val serverVariables = buildServerVariables(information)
    val environmentSectionKey = SecretExpressionSource.ENVIRONMENT_VARIABLES.contextSection
    val environmentSection = context.getContextNode().node(environmentSectionKey).copy()
    for ((key, value) in serverVariables) {
        environmentSection.node(key).set(value)
    }
    context.setContextSection(environmentSectionKey, environmentSection)
}
