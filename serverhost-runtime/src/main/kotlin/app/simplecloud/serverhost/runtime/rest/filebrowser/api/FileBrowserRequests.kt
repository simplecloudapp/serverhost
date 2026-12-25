package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import app.simplecloud.serverhost.runtime.rest.auth.AuthenticatedRestApiRequest
import app.simplecloud.serverhost.runtime.rest.auth.RestApiAuth
import app.simplecloud.serverhost.runtime.rest.auth.RestApiPermissionAction
import app.simplecloud.serverhost.runtime.rest.filebrowser.FileBrowserRequestException
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserPath
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserPathResolver
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.RoutingContext
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedByteChannelException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.apache.logging.log4j.LogManager
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.nio.channels.ClosedChannelException
import kotlin.coroutines.cancellation.CancellationException

/**
 * The edge every file browser route goes through. It authenticates the request, resolves each request path once and
 * checks the permission for that resolved path, runs the route on [ioDispatcher], because the operations block on
 * file I/O, and turns a refused request into its error response.
 */
internal class FileBrowserRequests(
    val auth: RestApiAuth,
    private val pathResolver: FileBrowserPathResolver,
    private val ioDispatcher: CoroutineDispatcher,
) {

    private val logger = LogManager.getLogger(FileBrowserRequests::class.java)

    @Suppress("TooGenericExceptionCaught") // a request that fails unexpectedly gets a 500 and the server serves on
    suspend fun respondAuthenticated(
        context: RoutingContext,
        handle: suspend RoutingContext.(AuthenticatedRestApiRequest) -> Unit,
    ) {
        val call = context.call
        try {
            withContext(ioDispatcher) {
                val request = auth.authenticate(call.request.headers)
                context.handle(request)
            }
        } catch (error: FileBrowserRequestException) {
            val response = FileBrowserErrorResponse(error.message ?: "Request failed", error.secretReferences)
            call.respond(error.status, response)
        } catch (error: RestApiRequestException) {
            call.respond(error.status, FileBrowserErrorResponse(error.message ?: "Request failed"))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            handleUnexpectedError(call, error)
        }
    }

    /**
     * Resolves [requestedPath] below [rootId] and requires [action] on the resolved path. The permission is checked
     * on the path as its text names it, before the disk is looked at (ignore rules, reserved names, symbolic links),
     * so that a request without the permission learns nothing about the disk. The operation must use the returned
     * path, so that it uses the file the permission was checked for.
     */
    fun resolvePermitted(
        request: AuthenticatedRestApiRequest,
        action: RestApiPermissionAction,
        rootId: String,
        requestedPath: String?,
        expectedDirectory: Boolean? = null,
    ): FileBrowserPath {
        val path = pathResolver.locate(rootId, requestedPath)
        auth.requireFileBrowserPermission(request, action, path.permissionTarget)
        pathResolver.rejectProtected(path, expectedDirectory)
        return path
    }

    /** Resolves the destination of moving [source] like [resolvePermitted] and requires write permission on it. */
    fun resolvePermittedMoveDestination(
        request: AuthenticatedRestApiRequest,
        rootId: String,
        requestedPath: String,
        source: FileBrowserPath,
    ): FileBrowserPath {
        val destination = pathResolver.locate(rootId, requestedPath)
        auth.requireFileBrowserPermission(request, RestApiPermissionAction.WRITE, destination.permissionTarget)
        pathResolver.rejectProtectedMoveDestination(destination, source)
        return destination
    }

    private suspend fun handleUnexpectedError(call: ApplicationCall, error: Exception) {
        val responseCommitted = call.response.isCommitted
        when {
            isClientDisconnect(error, responseCommitted) ->
                logger.debug("File browser client disconnected while a response was being sent: {}", error.message)

            responseCommitted -> logger.error("File browser request failed after its response had started", error)

            else -> {
                logger.error("File browser request failed", error)
                call.respond(HttpStatusCode.InternalServerError, FileBrowserErrorResponse("Internal server error"))
            }
        }
    }

    private fun isClientDisconnect(error: Throwable, responseCommitted: Boolean): Boolean {
        val causes = generateSequence(error) { current -> current.cause }
        return causes.any { cause -> isDisconnectCause(cause, responseCommitted) }
    }

    // Writing the response failed, or the connection closed after the response had started.
    private fun isDisconnectCause(cause: Throwable, responseCommitted: Boolean): Boolean {
        val responseWriteFailed = cause is ChannelWriteException || cause is ClosedByteChannelException
        val connectionClosed = cause is ClosedChannelException || cause is EOFException || cause is SocketException
        val connectionTerminated = cause is IOException && isConnectionTerminationMessage(cause.message)
        return responseWriteFailed || (responseCommitted && (connectionClosed || connectionTerminated))
    }

    private fun isConnectionTerminationMessage(message: String?): Boolean {
        val normalized = message.orEmpty().lowercase()
        return CONNECTION_TERMINATION_MESSAGES.any { terminationMessage -> terminationMessage in normalized }
    }

    private companion object {
        val CONNECTION_TERMINATION_MESSAGES =
            listOf("broken pipe", "connection reset", "connection aborted", "closed channel")
    }
}
