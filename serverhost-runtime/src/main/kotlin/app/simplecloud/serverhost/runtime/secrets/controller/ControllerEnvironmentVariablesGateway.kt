package app.simplecloud.serverhost.runtime.secrets.controller

/**
 * The controller's endpoint for the network's environment variables. The environment variables provider reaches the
 * controller only through it, so its tests can stand in for the controller.
 */
internal fun interface ControllerEnvironmentVariablesGateway {
    suspend fun listEnvironmentVariables(): Map<String, String>
}
