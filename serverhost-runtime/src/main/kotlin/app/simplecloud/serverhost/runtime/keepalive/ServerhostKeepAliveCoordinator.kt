package app.simplecloud.serverhost.runtime.keepalive

import app.simplecloud.serverhost.runtime.launcher.AppVersion
import app.simplecloud.serverhost.runtime.nats.NatsSender
import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.process.java.JavaInstallationCache
import build.buf.gen.simplecloud.controller.v2.ServerhostKeepAliveRequest
import build.buf.gen.simplecloud.controller.v2.ServerhostKeepAliveResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.apache.logging.log4j.LogManager
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.seconds

/**
 * Sends the controller a keep-alive over NATS, so that it knows this serverhost is running, and which version, Java
 * installations and resources it has. The next keep-alive follows 10 seconds after the previous one was answered or
 * failed. Each answer goes to [onResponse], which runs on the keep-alive's coroutine and must not block for long.
 *
 * @param dispatcher runs the keep-alives; tests pass one with virtual time
 */
class ServerhostKeepAliveCoordinator(
    private val natsSender: NatsSender,
    identity: ServerhostIdentity,
    private val startedAt: Long,
    private val javaInstallations: JavaInstallationCache,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val onResponse: (ServerhostKeepAliveResponse) -> Unit,
) {

    private val logger = LogManager.getLogger(ServerhostKeepAliveCoordinator::class.java)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val currentVersion = AppVersion.CURRENT ?: "unknown"
    private val serverhostId = identity.serverhostId
    private val subject = "${identity.networkId}.internal.serverhost.$serverhostId.keep-alive"

    /** Starts sending keep-alives. Call once. */
    fun start() {
        val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
            logger.error("Keep alive loop failed unexpectedly", throwable)
        }
        scope.launch(exceptionHandler) {
            while (isActive) {
                sendKeepAlive()
                delay(INTERVAL)
            }
        }
    }

    fun stop() {
        scope.cancel(CancellationException("Keep alive coordinator stopped"))
    }

    @Suppress("TooGenericExceptionCaught") // a failed keep-alive is logged and the next one is sent as usual
    private fun sendKeepAlive() {
        refreshJavaInstallations()
        val javaMajorVersions = javaInstallations.availableMajorVersions()
        val resourceSpecs = ServerhostResourceSpecsCollector.collect()
        val request = ServerhostKeepAliveRequest.newBuilder()
            .setServerhostId(serverhostId)
            .setTimestamp(System.currentTimeMillis())
            .setStartedAt(startedAt)
            .setCurrentVersion(currentVersion)
            .addAllInstalledJavaVersions(javaMajorVersions)
            .setResourceSpecs(resourceSpecs)
            .build()

        try {
            val pendingReply = natsSender.request(subject, request.toByteArray())
            val reply = pendingReply.get(REPLY_TIMEOUT.inWholeMilliseconds, TimeUnit.MILLISECONDS)
            val response = ServerhostKeepAliveResponse.parseFrom(reply.data)
            handOverResponse(response)
        } catch (_: TimeoutException) {
            logger.warn("Keep alive request timed out after {}", REPLY_TIMEOUT)
        } catch (e: CancellationException) {
            // jnats cancels a request's reply future when nobody answers it or the connection closes.
            if (!scope.isActive) {
                throw e
            }
            logger.warn("Keep alive request was cancelled (no responder, or the connection closed): {}", e.message)
        } catch (e: Exception) {
            logger.warn("Keep alive request failed: {}", e.message)
        }
    }

    @Suppress("TooGenericExceptionCaught") // a failed discovery must not stop the keep-alive
    private fun refreshJavaInstallations() {
        try {
            javaInstallations.refresh()
        } catch (e: Exception) {
            logger.warn("Java discovery failed, reporting the previously found versions: ${e.message}")
        }
    }

    @Suppress("TooGenericExceptionCaught") // a failing response handler must not stop the keep-alive
    private fun handOverResponse(response: ServerhostKeepAliveResponse) {
        try {
            onResponse(response)
        } catch (e: Exception) {
            logger.error("Error in keep alive response handler", e)
        }
    }

    private companion object {
        private val INTERVAL = 10.seconds
        private val REPLY_TIMEOUT = 10.seconds
    }
}
