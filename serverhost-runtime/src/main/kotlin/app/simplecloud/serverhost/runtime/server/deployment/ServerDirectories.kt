package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.server.baseConfig
import app.simplecloud.serverhost.runtime.server.niceId
import java.nio.file.Path

/**
 * Where server deployments keep their files.
 *
 * @param cachePath the serverhost cache, which holds the deployment cache entries
 * @param templatesDirectory the templates the start workflows copy from
 * @param runningDirectory the parent of every server directory
 */
data class ServerDirectories(
    val cachePath: Path,
    val templatesDirectory: Path,
    val runningDirectory: Path,
) {

    /**
     * Resolves the directory a server runs in: `persistent/<persistent server name>` for persistent servers,
     * `<group>/<nice ID>` otherwise.
     */
    fun resolveServerDirectory(information: StartServerInformation): Path {
        val request = information.startServerRequest
        return when {
            request.hasPersistentServer() -> resolvePersistentServerDirectory(information.groupOrPersistentServerName)
            else -> runningDirectory.resolve(Path.of(information.groupOrPersistentServerName, request.niceId))
        }
    }

    /** Resolves the directory of the persistent server [name]: `persistent/<name>`. */
    fun resolvePersistentServerDirectory(name: String): Path {
        return runningDirectory.resolve(Path.of("persistent", name))
    }
}
