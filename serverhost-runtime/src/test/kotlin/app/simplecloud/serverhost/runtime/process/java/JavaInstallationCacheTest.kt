package app.simplecloud.serverhost.runtime.process.java

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JavaInstallationCacheTest {

    @TempDir
    lateinit var temporaryDirectory: Path

    @Test
    fun `lookups reuse the last discovery, also for a missing version`() {
        val discoveries = AtomicInteger()
        val java21 = installation("21.0.8")
        val cache = JavaInstallationCache {
            discoveries.incrementAndGet()
            listOf(java21)
        }
        cache.refresh()

        repeat(2) {
            assertEquals(java21, cache.findFirstJavaOrRediscover("21"))
            assertNull(cache.findFirstJavaOrRediscover("25"))
            assertEquals(listOf(21), cache.availableMajorVersions())
        }
        assertEquals(1, discoveries.get())
    }

    @Test
    fun `nothing is found before the first refresh`() {
        val cache = JavaInstallationCache { listOf(installation("21.0.8")) }

        assertNull(cache.findFirstJavaOrRediscover("21"))
        assertEquals(emptyList(), cache.availableMajorVersions())
    }

    @Test
    fun `refresh replaces the installations, also with an empty result`() {
        val java8 = installation("1.8.0_462")
        val java21 = listOf(installation("21.0.8"), installation("21.0.7"))
        val detected = AtomicReference(java21 + java8)
        val cache = JavaInstallationCache { detected.get() }
        cache.refresh()
        assertEquals(listOf(8, 21), cache.availableMajorVersions())
        assertEquals(java8, cache.findFirstJavaOrRediscover("8"))

        val java25 = installation("25-ea")
        (java21 + java8).forEach(::uninstall)
        detected.set(listOf(java25))
        cache.refresh()
        assertEquals(listOf(25), cache.availableMajorVersions())
        assertEquals(java25, cache.findFirstJavaOrRediscover("25"))
        assertNull(cache.findFirstJavaOrRediscover("21"))

        uninstall(java25)
        detected.set(emptyList())
        cache.refresh()
        assertEquals(emptyList(), cache.availableMajorVersions())
        assertNull(cache.findFirstJavaOrRediscover("25"))
    }

    @Test
    fun `lookups read the previous discovery while a refresh is running`() {
        val java21 = installation("21.0.8")
        val java25 = installation("25.0.1")
        val refreshing = CountDownLatch(1)
        val finishRefresh = CountDownLatch(1)
        val discoveries = AtomicInteger()
        val cache = JavaInstallationCache {
            when (discoveries.getAndIncrement()) {
                0 -> listOf(java21)

                else -> {
                    refreshing.countDown()
                    check(finishRefresh.await(5, TimeUnit.SECONDS))
                    listOf(java25)
                }
            }
        }
        cache.refresh()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val refresh = executor.submit { cache.refresh() }
            assertTrue(refreshing.await(5, TimeUnit.SECONDS))
            assertEquals(java21, cache.findFirstJavaOrRediscover("21"))

            uninstall(java21)
            finishRefresh.countDown()
            refresh.get(5, TimeUnit.SECONDS)
            assertEquals(java25, cache.findFirstJavaOrRediscover("25"))
            assertNull(cache.findFirstJavaOrRediscover("21"))
        } finally {
            finishRefresh.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `a failed refresh keeps the previous discovery`() {
        val java21 = installation("21.0.8")
        val discoveryFails = AtomicReference(false)
        val cache = JavaInstallationCache {
            check(!discoveryFails.get()) { "Discovery failed" }
            listOf(java21)
        }
        cache.refresh()

        discoveryFails.set(true)
        assertFailsWith<IllegalStateException> { cache.refresh() }
        assertEquals(java21, cache.findFirstJavaOrRediscover("21"))
    }

    @Test
    fun `a lookup of a JDK that is gone discovers the JDKs again`() {
        val upgradedFrom = installation("21.0.7")
        val upgradedTo = installation("21.0.8")
        val detected = AtomicReference(listOf(upgradedFrom))
        val discoveries = AtomicInteger()
        val cache = JavaInstallationCache {
            discoveries.incrementAndGet()
            detected.get()
        }
        cache.refresh()

        Files.delete(Path.of(upgradedFrom.executablePath))
        detected.set(listOf(upgradedTo))

        assertEquals(upgradedTo, cache.findFirstJavaOrRediscover("21"))
        assertEquals(upgradedTo, cache.findFirstJavaOrRediscover("21"))
        assertEquals(2, discoveries.get())
    }

    @Test
    fun `a JDK still on disk that one discovery missed stays for that refresh`() {
        val java21 = installation("21.0.8")
        val java25 = installation("25.0.1")
        val detected = AtomicReference(listOf(java21, java25))
        val cache = JavaInstallationCache { detected.get() }
        cache.refresh()

        // Java 21's `java -version` timed out, say.
        detected.set(listOf(java25))
        cache.refresh()
        assertEquals(listOf(21, 25), cache.availableMajorVersions())
        assertEquals(java21, cache.findFirstJavaOrRediscover("21"))

        cache.refresh()
        assertEquals(listOf(25), cache.availableMajorVersions())
        assertNull(cache.findFirstJavaOrRediscover("21"))
    }

    private fun uninstall(installation: JavaInstallation) {
        Files.delete(Path.of(installation.executablePath))
    }

    // Lookups check that the cached `java` still exists, so each installation gets a file.
    private fun installation(version: String): JavaInstallation {
        val javaHome = temporaryDirectory.resolve(version)
        val javaExecutable = javaHome.resolve("bin/java")
        Files.createDirectories(javaExecutable.parent)
        Files.createFile(javaExecutable)
        return JavaInstallation(
            version = version,
            executablePath = javaExecutable.toString(),
        )
    }
}
