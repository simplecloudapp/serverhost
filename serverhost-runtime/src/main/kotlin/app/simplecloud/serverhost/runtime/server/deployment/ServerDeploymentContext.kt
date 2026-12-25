package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.minecraft.PlatformMapper
import app.simplecloud.serverhost.runtime.server.deployment.port.ServerPorts
import app.simplecloud.serverhost.workflows.Workflows

/**
 * What all server deployments of this serverhost share.
 *
 * @param platformMapper maps a server's software to the platform its start workflows use
 */
class ServerDeploymentContext(
    val directories: ServerDirectories,
    val workflows: Workflows,
    val platformMapper: PlatformMapper,
    val launchTools: ServerLaunchTools,
    val events: ServerEvents,
    val ports: ServerPorts,
) {

    /**
     * The deployment cache entries, in the cache of [directories].
     */
    val cache = DeploymentInformationCache(directories.cachePath)
}
