package app.simplecloud.serverhost.runtime.test

import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Records the info messages logged by the logger of [loggedClass] until it is closed.
 */
fun startRecordingInfo(loggedClass: Class<*>): RecordedLogMessages = startRecording(loggedClass, Level.INFO)

/**
 * Records the warnings logged by the logger of [loggedClass] until it is closed.
 */
fun startRecordingWarnings(loggedClass: Class<*>): RecordedLogMessages = startRecording(loggedClass, Level.WARN)

/**
 * Records the errors logged by the logger of [loggedClass] until it is closed.
 */
fun startRecordingErrors(loggedClass: Class<*>): RecordedLogMessages = startRecording(loggedClass, Level.ERROR)

private fun startRecording(loggedClass: Class<*>, level: Level): RecordedLogMessages {
    val logger = LogManager.getLogger(loggedClass) as Logger
    val recorder = RecordedLogMessages(logger, level)
    recorder.start()
    logger.addAppender(recorder)
    return recorder
}

/**
 * The messages logged at [level], and the exceptions logged with them.
 */
class RecordedLogMessages(
    private val logger: Logger,
    private val level: Level,
) : AbstractAppender("recorded-log-messages-${UUID.randomUUID()}", null, null, true, Property.EMPTY_ARRAY),
    AutoCloseable {

    val messages = CopyOnWriteArrayList<String>()
    val exceptions = CopyOnWriteArrayList<Throwable>()

    override fun append(event: LogEvent) {
        if (event.level != level) return
        messages += event.message.formattedMessage
        val exception = event.thrown
        if (exception != null) exceptions += exception
    }

    override fun close() {
        logger.removeAppender(this)
        stop()
    }
}
