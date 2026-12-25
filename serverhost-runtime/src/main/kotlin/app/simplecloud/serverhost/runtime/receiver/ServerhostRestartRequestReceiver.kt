package app.simplecloud.serverhost.runtime.receiver

import app.simplecloud.serverhost.runtime.nats.NatsSender
import io.nats.client.Dispatcher
import io.nats.client.Message
import org.apache.logging.log4j.LogManager

/**
 * Passes the controller's restart requests to [requestRestart]. In the runtime that is the restart coordinator, which
 * ignores a request while an update or restart command runs or was started recently. The request carries no payload.
 * The empty reply only confirms that the request arrived, whether or not it leads to a restart; it is sent before
 * [requestRestart] runs, as a restart ends this process.
 */
class ServerhostRestartRequestReceiver(
    private val networkId: String,
    private val serverHostId: String,
    private val natsSender: NatsSender,
    private val requestRestart: () -> Unit,
) {

    private val logger = LogManager.getLogger(ServerhostRestartRequestReceiver::class.java)

    fun subscribe(dispatcher: Dispatcher) {
        dispatcher.subscribe("$networkId.serverhost.$serverHostId.restart") { message ->
            acknowledgeAndRequestRestart(message)
        }
    }

    private fun acknowledgeAndRequestRestart(message: Message) {
        logger.info("Controller requested a serverhost restart")
        publishEmptyReply(message.replyTo)
        requestRestart()
    }

    private fun publishEmptyReply(replyTo: String?) {
        if (replyTo.isNullOrBlank()) return

        try {
            natsSender.publish(replyTo, ByteArray(0))
        } catch (e: IllegalStateException) {
            logger.error("Failed to acknowledge the restart request; restarting anyway", e)
        }
    }
}
