package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.auth.RestApiPermissionAction
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.CompressPathRequest
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.DecompressPathRequest
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserArchives
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post

/** The routes that compress files and directories and extract archives. */
internal fun Route.installArchiveRoutes(requests: FileBrowserRequests, archives: FileBrowserArchives) {
    post("/files/compress") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val body = call.receive<CompressPathRequest>()
            val source = requests.resolvePermitted(request, RestApiPermissionAction.READ, rootId, body.sourcePath)
            val destination =
                requests.resolvePermitted(request, RestApiPermissionAction.WRITE, rootId, body.destinationPath)
            call.respond(archives.compress(source, destination, body.replace))
        }
    }
    post("/files/decompress") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val body = call.receive<DecompressPathRequest>()
            val source = requests.resolvePermitted(request, RestApiPermissionAction.READ, rootId, body.sourcePath)
            val destination = requests.resolvePermitted(
                request,
                RestApiPermissionAction.WRITE,
                rootId,
                body.destinationPath,
                expectedDirectory = true,
            )
            call.respond(archives.decompress(source, destination, body.replace))
        }
    }
}
