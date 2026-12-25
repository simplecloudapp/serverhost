package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.auth.AuthenticatedRestApiRequest
import app.simplecloud.serverhost.runtime.rest.auth.FileBrowserPermissionTarget
import app.simplecloud.serverhost.runtime.rest.auth.RestApiPermissionAction
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserDirectoryResponse
import app.simplecloud.serverhost.runtime.rest.filebrowser.model.FileBrowserRootsResponse
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserListing
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserPathResolver
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserServerDirectories
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/** The routes that find roots and server directories and list files. */
internal fun Route.installListingRoutes(
    requests: FileBrowserRequests,
    pathResolver: FileBrowserPathResolver,
    serverDirectories: FileBrowserServerDirectories,
    listing: FileBrowserListing,
) {
    get("/roots") {
        requests.respondAuthenticated(this) { request ->
            val rootIds = pathResolver.publicRoots.map { root -> root.id }
            val permittedRootIds =
                requests.auth.permittedFileBrowserRootIds(request, RestApiPermissionAction.READ, rootIds)
            if (permittedRootIds.isEmpty()) {
                throw RestApiRequestException("Missing permission: filebrowser:read", HttpStatusCode.Forbidden)
            }
            val permittedRoots = pathResolver.publicRoots.filter { root -> root.id in permittedRootIds }
            call.respond(FileBrowserRootsResponse(permittedRoots))
        }
    }
    get("/servers/{serverId}/directory") {
        requests.respondAuthenticated(this) { request ->
            val directory = serverDirectories.findRunningServerDirectory(requirePathParameter(this, "serverId"))
            requireReadPermission(requests, request, directory)
            call.respond(directory)
        }
    }
    get("/persistent-servers/{name}/directory") {
        requests.respondAuthenticated(this) { request ->
            val directory = serverDirectories.findPersistentServerDirectory(requirePathParameter(this, "name"))
            requireReadPermission(requests, request, directory)
            call.respond(directory)
        }
    }
    get("/files") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val directory =
                requests.resolvePermitted(request, RestApiPermissionAction.READ, rootId, queryParameter(this, "path"))
            call.respond(listing.list(directory, optionalIntQueryParameter(this, "depth")))
        }
    }
    get("/files/tree") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val tree = requests.resolvePermitted(
                request,
                RestApiPermissionAction.READ,
                rootId,
                queryParameter(this, "path"),
            )
            val response = listing.listTree(
                tree = tree,
                limit = optionalIntQueryParameter(this, "limit"),
                cursor = queryParameter(this, "cursor"),
                snapshotId = queryParameter(this, "snapshot"),
            )
            call.respond(response)
        }
    }
}

private fun requireReadPermission(
    requests: FileBrowserRequests,
    request: AuthenticatedRestApiRequest,
    directory: FileBrowserDirectoryResponse,
) {
    val target = FileBrowserPermissionTarget(directory.root, directory.path)
    requests.auth.requireFileBrowserPermission(request, RestApiPermissionAction.READ, target)
}
