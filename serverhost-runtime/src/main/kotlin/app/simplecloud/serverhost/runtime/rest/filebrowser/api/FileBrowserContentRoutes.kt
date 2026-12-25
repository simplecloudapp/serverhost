package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.auth.RestApiPermissionAction
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserTransfers
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileDownload
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.put
import kotlinx.coroutines.CoroutineDispatcher
import java.nio.charset.StandardCharsets

/** The routes that read, download and upload file contents. */
internal fun Route.installContentRoutes(
    requests: FileBrowserRequests,
    transfers: FileBrowserTransfers,
    ioDispatcher: CoroutineDispatcher,
) {
    get("/files/content") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val path = requireQueryParameter(this, "path")
            val file = requests.resolvePermitted(request, RestApiPermissionAction.READ, rootId, path)
            call.respond(transfers.readText(file))
        }
    }
    put("/files/content") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val path = requireQueryParameter(this, "path")
            val file = requests.resolvePermitted(request, RestApiPermissionAction.WRITE, rootId, path)
            transfers.write(file, call.receiveChannel())
            call.respond(HttpStatusCode.NoContent)
        }
    }
    patch("/files/content/chunk") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val path = requireQueryParameter(this, "path")
            val offset = requireLongQueryParameter(this, "offset")
            val totalBytes = requireLongQueryParameter(this, "totalBytes")
            val file = requests.resolvePermitted(request, RestApiPermissionAction.WRITE, rootId, path)
            val uploadId = requireQueryParameter(this, "uploadId")
            call.respond(transfers.writeChunk(file, uploadId, offset, totalBytes, call.receiveChannel()))
        }
    }
    get("/files/download") {
        requests.respondAuthenticated(this) { request ->
            val rootId = requireQueryParameter(this, "root")
            val path = requireQueryParameter(this, "path")
            val file = requests.resolvePermitted(request, RestApiPermissionAction.READ, rootId, path)
            respondDownload(transfers.openDownload(file), ioDispatcher)
        }
    }
}

private suspend fun RoutingContext.respondDownload(download: FileDownload, ioDispatcher: CoroutineDispatcher) {
    val disposition = ContentDisposition.Attachment
        .withParameter(ContentDisposition.Parameters.FileName, download.fileName)
    call.response.header(HttpHeaders.ContentDisposition, disposition.toString())
    when (download) {
        is FileDownload.OpenFile -> download.channel.use { channel ->
            call.respond(OpenFileContent(channel, ioDispatcher))
        }

        is FileDownload.PlaceholderText -> {
            val content = download.content.toByteArray(StandardCharsets.UTF_8)
            call.respondBytes(content, ContentType.Application.OctetStream)
        }
    }
}
