package app.simplecloud.serverhost.runtime.minecraft.plugins

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals

class CachedPluginSourceTest {

    private val request = PluginRequest("plugin", "1.21", "paper", "Plugin")
    private val found = PluginLookup.Found(PluginRelease("https://cdn.test/Plugin.jar", "Plugin.jar", "1.0"))

    @Test
    fun `remembers a found release`() {
        val source = ScriptedSource(found, PluginLookup.Unavailable("must not be asked"))
        val cached = CachedPluginSource(source)

        val first = cached.findRelease(request)
        val second = cached.findRelease(request)

        assertEquals(found, first)
        assertEquals(found, second)
        assertEquals(1, source.requests.size)
    }

    @Test
    fun `asks again after a failed lookup`() {
        val source = ScriptedSource(PluginLookup.Unavailable("Modrinth is down"), found)
        val cached = CachedPluginSource(source)

        val failed = cached.findRelease(request)
        val retried = cached.findRelease(request)

        assertEquals(PluginLookup.Unavailable("Modrinth is down"), failed)
        assertEquals(found, retried)
        assertEquals(2, source.requests.size)
    }

    /** Answers the lookups with [answers] in order and records the requests. */
    private class ScriptedSource(vararg answers: PluginLookup) : PluginSource {
        private val answers = answers.toList()
        val requests = CopyOnWriteArrayList<PluginRequest>()

        override fun findRelease(request: PluginRequest): PluginLookup {
            requests += request
            return answers[requests.size - 1]
        }

        override fun cacheFolder(request: PluginRequest): String = "folder"
    }
}
