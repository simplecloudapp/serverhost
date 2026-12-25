package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.nats.NatsSender
import build.buf.gen.simplecloud.controller.v2.InternalServerCleanupCompleteEvent
import build.buf.gen.simplecloud.controller.v2.InternalServerStartingEvent
import build.buf.gen.simplecloud.controller.v2.InternalServerStoppedEvent
import org.apache.logging.log4j.LogManager

/**
 * Tells the controller about a server's lifecycle over NATS (`<network>.server.<server-id>.<event>`).
 * Publishing failures are logged, never thrown.
 */
class ServerEvents(
    private val natsSender: NatsSender,
    private val networkId: String,
    private val serverHostIp: String,
) {

    fun publishStarting(serverId: String, port: Int) {
        val event = InternalServerStartingEvent.newBuilder()
            .setServerId(serverId)
            .setIp(serverHostIp)
            .setPort(port)
            .setTimestamp(System.currentTimeMillis())
            .build()
        publish(serverId, "starting", event.toByteArray())
    }

    // The exit code is always reported as 0, because the serverhost only learns it on Docker (screen and tmux don't
    // report it); [crashed] carries whether the server failed. The start wrapper reports the server's own exit code in
    // its stopped event.
    fun publishStopped(serverId: String, crashed: Boolean, reason: String) {
        val event = InternalServerStoppedEvent.newBuilder()
            .setServerId(serverId)
            .setExitCode(0)
            .setCrashed(crashed)
            .setReason(reason)
            .setTimestamp(System.currentTimeMillis())
            .build()
        publish(serverId, "stopped", event.toByteArray())
    }

    fun publishCleanupComplete(serverId: String) {
        val event = InternalServerCleanupCompleteEvent.newBuilder()
            .setServerId(serverId)
            .setTimestamp(System.currentTimeMillis())
            .build()
        publish(serverId, "cleanup-complete", event.toByteArray())
    }

    @Suppress("TooGenericExceptionCaught") // a lost event must never fail the server's lifecycle
    private fun publish(serverId: String, eventType: String, eventBytes: ByteArray) {
        try {
            val subject = "$networkId.server.$serverId.$eventType"
            natsSender.publish(subject, eventBytes)
            logger.info("Published $eventType event for server $serverId")
        } catch (exception: Exception) {
            logger.warn("Failed to publish $eventType event for server $serverId", exception)
        }
    }

    private companion object {
        private val logger = LogManager.getLogger(ServerEvents::class.java)
    }
}
