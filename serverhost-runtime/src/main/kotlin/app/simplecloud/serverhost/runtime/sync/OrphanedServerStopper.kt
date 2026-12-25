package app.simplecloud.serverhost.runtime.sync

import app.simplecloud.controller.web.apis.ServersApi
import app.simplecloud.controller.web.infrastructure.ClientException
import app.simplecloud.controller.web.infrastructure.ServerException
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployment
import app.simplecloud.serverhost.runtime.server.deployment.ServerDeployments
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.minutes

/**
 * Stops the local servers the controller no longer lists for this serverhost, so that a server the controller has
 * forgotten doesn't keep running here. It checks once a minute while NATS is connected; the runtime reports each change
 * through [checkWhileNatsConnected].
 *
 * It runs only while NATS is connected, and checks first one minute after it connects. While part of the system is
 * down, the controller's list may be incomplete, and stopping servers because of it would end servers that are fine.
 * So the check pauses while NATS is disconnected, a sign that part of the system is down. The controller's own server
 * deletion follows the same rule (`internal/server/delete.go`).
 *
 * @param dispatcher runs the checks; tests pass one with virtual time
 */
class OrphanedServerStopper(
    private val serversApi: ServersApi,
    private val networkId: String,
    private val serverhostId: String,
    private val deployments: ServerDeployments,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val loop = AtomicReference<Job?>(null)

    /** Checks once a minute while [connected] is true, and not at all while it is false. */
    fun checkWhileNatsConnected(connected: Boolean) {
        when {
            connected -> resume()
            else -> pause()
        }
    }

    // Starts checking once a minute, unless it is checking already.
    @Synchronized
    private fun resume() {
        val runningLoop = loop.get()
        if (runningLoop != null && runningLoop.isActive) {
            return
        }
        logger.info("Checking for orphaned servers once a minute")
        loop.set(scope.launch { checkEveryMinute() })
    }

    // Stops checking until the next resume.
    @Synchronized
    private fun pause() {
        val runningLoop = loop.getAndSet(null) ?: return
        logger.info("Pausing the check for orphaned servers")
        runningLoop.cancel()
    }

    /** Stops checking for good. */
    fun stop() {
        scope.cancel()
    }

    /**
     * Stops every local server the controller doesn't list for this serverhost. Stops nothing when the list can't be
     * fetched or read.
     */
    internal fun stopOrphanedServers() {
        val listedServerIds = fetchListedServerIds() ?: return
        val orphanedServers = deployments.listAll().filter { deployment -> deployment.serverId !in listedServerIds }
        when {
            orphanedServers.isEmpty() -> logger.debug("No orphaned servers: the controller lists every local server")
            else -> logger.warn("Stopping {} servers the controller no longer lists", orphanedServers.size)
        }
        for (deployment in orphanedServers) {
            stopServer(deployment)
        }
    }

    private suspend fun CoroutineScope.checkEveryMinute() {
        while (isActive) {
            delay(CHECK_INTERVAL)
            stopOrphanedServers()
        }
    }

    // Returns null when the list can't be fetched or read.
    @Suppress("TooGenericExceptionCaught") // a list that can't be read stops nothing, whatever the client throws
    private fun fetchListedServerIds(): Set<String>? {
        return try {
            // Both are passed as null on purpose: the generated client sends offset=0 by default, and the controller
            // rejects an offset without a limit. Without either, it lists every server.
            val response = serversApi.listServers(
                xNetworkID = networkId,
                serverhostId = serverhostId,
                limit = null,
                offset = null,
            )
            // The controller encodes an empty list as null.
            val servers = response.servers.orEmpty()
            servers.mapNotNull { server -> server.serverId }.toSet()
        } catch (e: ClientException) {
            logListFailure(e.statusCode)
            null
        } catch (e: ServerException) {
            logListFailure(e.statusCode)
            null
        } catch (e: IOException) {
            logger.error("Failed to list this serverhost's servers at the controller", e)
            null
        } catch (e: RuntimeException) {
            // The generated client fails like this on a redirect or a body that isn't the expected JSON.
            logger.error("Failed to read the controller's list of this serverhost's servers", e)
            null
        }
    }

    // Only the status, for both kinds of failure: a ServerException's message holds the whole response body.
    private fun logListFailure(statusCode: Int) {
        logger.error("Failed to list this serverhost's servers at the controller: status {}", statusCode)
    }

    @Suppress("TooGenericExceptionCaught") // a server that fails to stop must not keep the others running
    private fun stopServer(deployment: ServerDeployment) {
        logger.warn("Stopping orphaned server {} ({})", deployment.serverId, deployment.niceId)
        try {
            deployment.stop()
        } catch (e: Exception) {
            logger.error("Failed to stop orphaned server {}", deployment.serverId, e)
        }
    }

    private companion object {
        private val logger = LogManager.getLogger(OrphanedServerStopper::class.java)
        private val CHECK_INTERVAL = 1.minutes
    }
}
