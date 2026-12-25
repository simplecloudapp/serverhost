package app.simplecloud.serverhost.runtime.keepalive

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServerhostResourceSpecsCollectorTest {

    @Test
    fun `collects the memory, disk space and operating system of this machine`() {
        val resourceSpecs = ServerhostResourceSpecsCollector.collect()

        assertTrue(resourceSpecs.totalMemoryBytes > 0)
        assertTrue(resourceSpecs.totalDiskSpaceBytes > 0)
        assertTrue(resourceSpecs.availableDiskSpaceBytes in 0..resourceSpecs.totalDiskSpaceBytes)
        assertEquals(System.getProperty("os.name").trim(), resourceSpecs.operatingSystem)
        assertEquals(System.getProperty("os.version").trim(), resourceSpecs.operatingSystemVersion)
        assertEquals(System.getProperty("os.arch").trim(), resourceSpecs.architecture)
    }

    @Test
    fun `reports available disk space up to the total`() {
        assertTrue(ServerhostResourceSpecsCollector.isPlausibleAvailableDiskSpace(0, 100))
        assertTrue(ServerhostResourceSpecsCollector.isPlausibleAvailableDiskSpace(100, 100))
        assertFalse(ServerhostResourceSpecsCollector.isPlausibleAvailableDiskSpace(101, 100))
    }

    @Test
    fun `reports available disk space when the total is unknown`() {
        assertTrue(ServerhostResourceSpecsCollector.isPlausibleAvailableDiskSpace(500, -1))
        assertTrue(ServerhostResourceSpecsCollector.isPlausibleAvailableDiskSpace(500, 0))
    }

    @Test
    fun `doesn't report negative available disk space`() {
        assertFalse(ServerhostResourceSpecsCollector.isPlausibleAvailableDiskSpace(-1, 100))
        assertFalse(ServerhostResourceSpecsCollector.isPlausibleAvailableDiskSpace(-1, -1))
    }
}
