package app.simplecloud.serverhost.runtime.minecraft.plugins

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Remembers the releases [source] found for 10 minutes, so that servers starting in that time don't ask the
 * repository again. A failed lookup isn't remembered: the next one asks the repository again.
 */
class CachedPluginSource(private val source: PluginSource) : PluginSource {

    private val releases = ConcurrentHashMap<PluginRequest, CachedRelease>()

    override fun findRelease(request: PluginRequest): PluginLookup {
        val cached = releases[request]
        val now = System.nanoTime()
        return when {
            cached != null && now - cached.foundAtNanos < TIME_TO_LIVE_NANOS -> PluginLookup.Found(cached.release)
            else -> findAndRemember(request)
        }
    }

    override fun cacheFolder(request: PluginRequest): String = source.cacheFolder(request)

    private fun findAndRemember(request: PluginRequest): PluginLookup {
        val lookup = source.findRelease(request)
        if (lookup is PluginLookup.Found) {
            releases[request] = CachedRelease(lookup.release, System.nanoTime())
        }
        return lookup
    }

    private data class CachedRelease(val release: PluginRelease, val foundAtNanos: Long)

    private companion object {
        val TIME_TO_LIVE_NANOS = TimeUnit.MINUTES.toNanos(10)
    }
}
