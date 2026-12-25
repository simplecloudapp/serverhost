package app.simplecloud.serverhost.workflows.executor

import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * The `time` section of a workflow's context node, such as `{{ time.now.date }}`. It exists so that the context only
 * holds the section; the values are taken once, when the context is created, so they stay the same for the whole
 * workflow.
 */
internal object TimeVariables {

    fun create(clock: Clock): ConfigurationNode {
        val instant = clock.instant()
        val localNow = instant.atZone(clock.zone).truncatedTo(ChronoUnit.SECONDS)
        val utcNow = instant.atZone(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS)

        return BasicConfigurationNode.root().apply {
            node("zoneId").set(clock.zone.id)
            node("now").set(createDateTimeNode(localNow, instant))
            node("utc").set(createDateTimeNode(utcNow, instant))
        }
    }

    private fun createDateTimeNode(dateTime: ZonedDateTime, instant: Instant): ConfigurationNode {
        return BasicConfigurationNode.root().apply {
            node("iso").set(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(dateTime.toOffsetDateTime()))
            node("instant").set(DateTimeFormatter.ISO_INSTANT.format(instant))
            node("date").set(DateTimeFormatter.ISO_LOCAL_DATE.format(dateTime.toLocalDate()))
            node("time").set(DateTimeFormatter.ISO_LOCAL_TIME.format(dateTime.toLocalTime()))
            node("dateTime").set(DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(dateTime.toLocalDateTime()))
            node("epochMillis").set(instant.toEpochMilli())
            node("epochSeconds").set(instant.epochSecond)
            node("year").set(dateTime.year)
            node("month").set(dateTime.monthValue)
            node("dayOfMonth").set(dateTime.dayOfMonth)
            node("dayOfWeek").set(dateTime.dayOfWeek.name)
            node("hour").set(dateTime.hour)
            node("minute").set(dateTime.minute)
            node("second").set(dateTime.second)
        }
    }
}
