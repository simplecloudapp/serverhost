package app.simplecloud.serverhost.runtime.server.deployment.port

/**
 * The ports of this serverhost's server deployments.
 *
 * @param defaultRange where a server's port is allocated when it declares no start port
 * @param finder the ports handed out to all deployments of this serverhost
 */
class ServerPorts(
    val defaultRange: IntRange,
    val finder: PortFinder,
)
