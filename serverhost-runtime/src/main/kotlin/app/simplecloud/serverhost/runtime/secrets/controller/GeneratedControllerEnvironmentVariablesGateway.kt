package app.simplecloud.serverhost.runtime.secrets.controller

import app.simplecloud.controller.web.apis.EnvironmentVariablesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class GeneratedControllerEnvironmentVariablesGateway(
    private val environmentVariablesApi: EnvironmentVariablesApi,
    private val networkId: String,
) : ControllerEnvironmentVariablesGateway {

    override suspend fun listEnvironmentVariables(): Map<String, String> = withContext(Dispatchers.IO) {
        val response = environmentVariablesApi.listEnvironmentVariables(networkId)
        val variables = requireNotNull(response.environmentVariables) {
            "Environment-variable response is missing environment_variables"
        }
        variables.associate { variable ->
            val key = requireNotNull(variable.key) { "Environment variable is missing its key" }
            val value = requireNotNull(variable.value) { "Environment variable '$key' is missing its value" }
            key to value
        }
    }
}
