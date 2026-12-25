package app.simplecloud.serverhost.configurator

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference

internal class ConfiguratorTestClock : Clock() {
    private val now = AtomicReference(Instant.parse("2026-09-06T12:00:00Z"))

    fun advance(duration: Duration) {
        now.updateAndGet { it.plus(duration) }
    }

    override fun instant(): Instant = now.get()

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = fixed(instant(), zone)
}
