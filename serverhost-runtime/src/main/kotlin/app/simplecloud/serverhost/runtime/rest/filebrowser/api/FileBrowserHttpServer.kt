package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.SERVER_INTERNAL_DIRECTORY
import app.simplecloud.serverhost.runtime.rest.auth.RestApiAuth
import app.simplecloud.serverhost.runtime.rest.controller.ControllerTokenVerifier
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserArchives
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserChunkUploadManager
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserLimits
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserListing
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserPathOperations
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserPathResolver
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserServerDirectories
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.FileBrowserTransfers
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import app.simplecloud.serverhost.runtime.server.deployment.ServerDirectories
import io.ktor.http.*
import io.ktor.openapi.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.plugins.partialcontent.*
import io.ktor.server.plugins.swagger.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.routing.openapi.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import org.apache.logging.log4j.LogManager
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.createDirectories

/**
 * The file browser REST API on [host]:[port]; port 0 disables it. The dashboard and the `sc` CLI reach it through the
 * gateway tunnel.
 *
 * @param installDirectory the serverhost's install directory, which must be one of the [roots]
 */
class FileBrowserHttpServer(
    private val host: String,
    private val port: Int,
    private val roots: List<Path>,
    private val cachePath: Path,
    private val tokenVerifier: ControllerTokenVerifier,
    private val networkId: String,
    private val serverhostId: String,
    private val deployments: ServerDeployments,
    private val serverDirectories: ServerDirectories,
    private val secretFileAccessCoordinator: SecretFileAccessCoordinator,
    private val installDirectory: Path = Path.of("."),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val logger = LogManager.getLogger(FileBrowserHttpServer::class.java)

    /** Starts the API unless it is disabled, and returns whether it runs. */
    fun start(): Boolean {
        if (port == 0) {
            logger.info("File browser REST API disabled")
            return false
        }

        embeddedServer(
            factory = Netty,
            environment = applicationEnvironment(),
            configure = {
                connectors += EngineConnectorBuilder().apply {
                    host = this@FileBrowserHttpServer.host
                    port = this@FileBrowserHttpServer.port
                }
                responseWriteTimeoutSeconds = FILE_RESPONSE_WRITE_TIMEOUT_SECONDS
            },
            module = { installModule(this) },
        ).start(wait = false)
        logger.info("File browser REST API listening on {}:{}", host, port)
        return true
    }

    /**
     * Creates the root directories and the chunk upload directory, and installs the API into [application]. It runs
     * when the server starts, so a disabled file browser creates no directories.
     */
    internal fun installModule(application: Application) {
        for (root in roots) {
            root.createDirectories()
        }
        val pathResolver = FileBrowserPathResolver(
            configuredRoots = roots,
            installDirectory = installDirectory,
            pathVariables = mapOf("cache-dir" to cachePath),
        )
        val limits = FileBrowserLimits.DEFAULT
        // Below the serverhost's own folder, which the file browser refuses to show or change, so that staged chunks
        // can't be read or deleted through it.
        val chunkUploadDirectory = cachePath.resolve(SERVER_INTERNAL_DIRECTORY).resolve("file-browser-uploads")
        val chunkUploads = FileBrowserChunkUploadManager(chunkUploadDirectory, limits)
        chunkUploads.clearUploadDirectory()
        val auth = RestApiAuth(tokenVerifier, networkId, serverhostId, pathResolver.installRootId)
        val requests = FileBrowserRequests(auth, pathResolver, ioDispatcher)

        installPlugins(application)
        application.routing {
            installStatusRoutes()
            route("/v0/file-browser") {
                installListingRoutes(
                    requests = requests,
                    pathResolver = pathResolver,
                    serverDirectories = FileBrowserServerDirectories(pathResolver, deployments, serverDirectories),
                    listing = FileBrowserListing(),
                )
                installContentRoutes(
                    requests = requests,
                    transfers = FileBrowserTransfers(secretFileAccessCoordinator, chunkUploads, limits),
                    ioDispatcher = ioDispatcher,
                )
                installPathRoutes(requests, FileBrowserPathOperations(secretFileAccessCoordinator))
                installArchiveRoutes(requests, FileBrowserArchives(secretFileAccessCoordinator, limits))
            }
        }
    }

    private fun installPlugins(application: Application) {
        application.install(ContentNegotiation) {
            json(
                Json {
                    ignoreUnknownKeys = true
                    encodeDefaults = true
                },
            )
        }
        application.install(CORS) {
            anyHost()
            allowHeader(HttpHeaders.Authorization)
            allowHeader(NETWORK_ID_HEADER)
            allowHeader(HttpHeaders.ContentType)
            allowHeader(HttpHeaders.Range)
            exposeHeader(HttpHeaders.AcceptRanges)
            exposeHeader(HttpHeaders.ContentDisposition)
            exposeHeader(HttpHeaders.ContentLength)
            exposeHeader(HttpHeaders.ContentRange)
            allowMethod(HttpMethod.Get)
            allowMethod(HttpMethod.Put)
            allowMethod(HttpMethod.Post)
            allowMethod(HttpMethod.Patch)
            allowMethod(HttpMethod.Delete)
        }
        application.install(PartialContent)
    }

    private fun Routing.installStatusRoutes() {
        swaggerUI("/swagger") {
            info = OpenApiInfo(
                title = "SimpleCloud Serverhost File Browser API",
                version = FILE_BROWSER_API_VERSION,
                description = API_DESCRIPTION,
            )
            source = OpenApiDocSource.Routing(
                contentType = ContentType.Application.Json,
            )
        }

        get("/v0/status") {
            call.respond(
                FileBrowserStatusResponse(
                    status = "ok",
                    service = "serverhost",
                    version = FILE_BROWSER_API_VERSION,
                    time = Instant.now().toString(),
                ),
            )
        }
    }

    private companion object {
        const val FILE_RESPONSE_WRITE_TIMEOUT_SECONDS = 5 * 60
        const val NETWORK_ID_HEADER = "X-Network-ID"

        // The version of this HTTP API, shown in the OpenAPI document and the status response. The dashboard requires
        // the field in the status response but only uses the response to see that the serverhost answers; the CLI
        // doesn't ask for the status.
        const val FILE_BROWSER_API_VERSION = "0.1.0"

        // Shown at the top of the OpenAPI document.
        const val API_DESCRIPTION =
            "A root is named by its ID or by a path variable such as `{{ cache-dir }}`. For a path variable, " +
                "`/files` and `/files/tree` answer with the configured root that contains it and paths relative to " +
                "that root; the other routes answer with the path variable and paths relative to it."
    }
}
