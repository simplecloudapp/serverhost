package app.simplecloud.serverhost.runtime.minecraft

import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class PlatformMapperTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `returns the lowercase platform when the mappings file is missing`() {
        val mapper = PlatformMapper(directory.resolve("missing.yml").toString())

        assertEquals("purpur", mapper.mapPlatform("Purpur"))
    }

    @Test
    fun `maps platforms from the platforms section`() {
        val file = directory.resolve("mappings.yml")
        file.writeText("platforms:\n  Purpur: Paper\n  folia: paper\n")

        val mapper = PlatformMapper(file.toString())

        assertEquals("paper", mapper.mapPlatform("PURPUR"))
        assertEquals("paper", mapper.mapPlatform("folia"))
        assertEquals("velocity", mapper.mapPlatform("Velocity"))
    }

    @Test
    fun `falls back to the modrinth section`() {
        val file = directory.resolve("mappings.yml")
        file.writeText("modrinth:\n  pufferfish: paper\n")

        assertEquals("paper", PlatformMapper(file.toString()).mapPlatform("pufferfish"))
    }

    @Test
    fun `broken yaml means no mappings`() {
        val file = directory.resolve("mappings.yml")
        file.writeText("platforms:\n  purpur: [unclosed\n")

        val mapper = PlatformMapper(file.toString())

        assertEquals("purpur", mapper.mapPlatform("Purpur"))
    }

    @Test
    fun `reloads changed mappings and clears them when the file is removed`() {
        val file = directory.resolve("mappings.yml")
        file.writeText("platforms:\n  purpur: paper\n")
        file.toFile().setLastModified(1_000_000L)
        val mapper = PlatformMapper(file.toString())
        assertEquals("paper", mapper.mapPlatform("purpur"))

        file.writeText("platforms:\n  purpur: spigot\n")
        file.toFile().setLastModified(1_000_000L)
        assertEquals("paper", mapper.mapPlatform("purpur"))

        file.toFile().setLastModified(2_000_000L)
        assertEquals("spigot", mapper.mapPlatform("purpur"))

        Files.delete(file)
        assertEquals("purpur", mapper.mapPlatform("purpur"))

        file.writeText("platforms:\n  purpur: folia\n")
        file.toFile().setLastModified(2_000_000L)
        assertEquals("folia", mapper.mapPlatform("purpur"))
    }

    @Test
    fun `reads the mappings file on first use`() {
        val file = directory.resolve("mappings.yml")
        file.writeText("platforms:\n  purpur: paper\n")
        val mapper = PlatformMapper(file.toString())

        file.writeText("platforms:\n  purpur: folia\n")

        assertEquals("folia", mapper.mapPlatform("purpur"))
    }

    @Test
    fun `concurrent first uses load the mappings once`() {
        val file = directory.resolve("mappings.yml")
        file.writeText("platforms:\n  purpur: paper\n")
        val mapper = PlatformMapper(file.toString())
        val logger = LogManager.getLogger(PlatformMapper::class.java) as Logger
        val appender = CapturingAppender()
        appender.start()
        logger.addAppender(appender)
        val executor = Executors.newFixedThreadPool(THREADS)
        val start = CountDownLatch(1)

        try {
            val results = (1..THREADS).map {
                CompletableFuture.supplyAsync({
                    start.await()
                    mapper.mapPlatform("purpur")
                }, executor)
            }
            start.countDown()

            assertEquals(List(THREADS) { "paper" }, results.map { it.get(5, TimeUnit.SECONDS) })
            assertEquals(1, appender.messages.count { it.startsWith("Loaded 1 platform mappings") })
        } finally {
            executor.shutdownNow()
            logger.removeAppender(appender)
            appender.stop()
        }
    }

    private class CapturingAppender : AbstractAppender("capturing", null, null, true, Property.EMPTY_ARRAY) {
        val messages = CopyOnWriteArrayList<String>()

        override fun append(event: LogEvent) {
            messages.add(event.message.formattedMessage)
        }
    }

    private companion object {
        const val THREADS = 16
    }
}
