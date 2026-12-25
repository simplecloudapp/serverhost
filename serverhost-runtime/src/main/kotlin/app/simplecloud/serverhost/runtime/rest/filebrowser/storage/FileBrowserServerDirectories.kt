package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserDirectoryResponse
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.server.deployment.ServerDirectories
import io.ktor.http.HttpStatusCode

/** Finds the directory of a server as a file browser root and path, so that the dashboard can open its files. */
internal class FileBrowserServerDirectories(
    private val pathResolver: FileBrowserPathResolver,
    private val deployments: ServerDeployments,
    private val directories: ServerDirectories,
) {

    fun findRunningServerDirectory(serverId: String): FileBrowserDirectoryResponse {
        val deployment = deployments.get(serverId)
            ?: throw RestApiRequestException("Server is not running", HttpStatusCode.NotFound)
        val runningDirectory = deployment.serverDirectory
            ?: throw RestApiRequestException("Server running directory not available yet", HttpStatusCode.NotFound)

        return pathResolver.resolveDirectoryUnderAnyRoot(runningDirectory)
            ?: throw RestApiRequestException(
                "Server running directory is not under a configured root",
                HttpStatusCode.NotFound,
            )
    }

    fun findPersistentServerDirectory(name: String): FileBrowserDirectoryResponse {
        val cleanName = name.trim()
        if (!isSinglePathSegment(cleanName)) {
            throw RestApiRequestException("Invalid persistent server name", HttpStatusCode.BadRequest)
        }

        val persistentDirectory = directories.resolvePersistentServerDirectory(cleanName)
        return pathResolver.resolveDirectoryUnderAnyRoot(persistentDirectory)
            ?: throw RestApiRequestException("Persistent server directory not found", HttpStatusCode.NotFound)
    }

    private fun isSinglePathSegment(name: String): Boolean {
        val namesADirectoryItself = name == "." || name == ".."
        val containsSeparator = '/' in name || '\\' in name
        return name.isNotEmpty() && !namesADirectoryItself && !containsSeparator
    }
}
