package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.auth.RestApiPermissionAction
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.CreateDirectoryRequest
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.MovePathRequest
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserPathOperations
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.patch
import io.ktor.server.routing.post

/** The routes that create directories and delete and move paths. */
internal fun Route.installPathRoutes(requests: FileBrowserRequests, operations: FileBrowserPathOperations) {
    delete("/files") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val path = requireQueryParameter(this, "path")
            val target = requests.resolvePermitted(request, RestApiPermissionAction.DELETE, rootId, path)
            operations.delete(target)
            call.respond(HttpStatusCode.NoContent)
        }
    }
    post("/directories") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val body = call.receive<CreateDirectoryRequest>()
            val directory = requests.resolvePermitted(
                request,
                RestApiPermissionAction.WRITE,
                rootId,
                body.path,
                expectedDirectory = true,
            )
            operations.createDirectory(directory)
            call.respond(HttpStatusCode.NoContent)
        }
    }
    patch("/files/move") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val body = call.receive<MovePathRequest>()
            val source = requests.resolvePermitted(request, RestApiPermissionAction.WRITE, rootId, body.sourcePath)
            val destination = requests.resolvePermittedMoveDestination(request, rootId, body.destinationPath, source)
            call.respond(operations.move(source, destination))
        }
    }
}
