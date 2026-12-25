package app.simplecloud.serverhost.runtime.keepalive

import build.buf.gen.simplecloud.controller.v2.ServerhostResourceSpecs
import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path

internal object ServerhostResourceSpecsCollector {

    fun collect(): ServerhostResourceSpecs {
        val resourceSpecs = ServerhostResourceSpecs.newBuilder()
            .setTotalMemoryBytes(totalMemoryBytes())
            .setTotalDiskSpaceBytes(UNAVAILABLE_BYTES)
            .setAvailableDiskSpaceBytes(UNAVAILABLE_BYTES)
            .setOperatingSystem(systemProperty("os.name"))
            .setOperatingSystemVersion(systemProperty("os.version"))
            .setArchitecture(systemProperty("os.arch"))

        addDiskSpace(resourceSpecs)
        return resourceSpecs.build()
    }

    @Suppress("TooGenericExceptionCaught") // whatever stops reading the memory, the keep-alive reports it unknown
    private fun totalMemoryBytes(): Long {
        return try {
            val operatingSystem = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean::class.java)
            val totalMemoryBytes = operatingSystem.totalMemorySize
            when {
                totalMemoryBytes > 0 -> totalMemoryBytes
                else -> UNAVAILABLE_BYTES
            }
        } catch (_: Exception) {
            // Such as an IllegalArgumentException on a JVM whose operating system bean isn't com.sun.management's.
            UNAVAILABLE_BYTES
        }
    }

    @Suppress("TooGenericExceptionCaught") // whatever stops reading the disk, the keep-alive reports its size unknown
    private fun addDiskSpace(resourceSpecs: ServerhostResourceSpecs.Builder) {
        try {
            val installationDirectory = Path.of(".").toAbsolutePath().normalize()
            val fileStore = Files.getFileStore(installationDirectory)
            val totalDiskSpaceBytes = fileStore.totalSpace
            val availableDiskSpaceBytes = fileStore.usableSpace

            if (totalDiskSpaceBytes > 0) {
                resourceSpecs.totalDiskSpaceBytes = totalDiskSpaceBytes
            }
            if (isPlausibleAvailableDiskSpace(availableDiskSpaceBytes, totalDiskSpaceBytes)) {
                resourceSpecs.availableDiskSpaceBytes = availableDiskSpaceBytes
            }
        } catch (_: Exception) {
            // Such as an IOException from a file store that can't be read; the unavailable values set above stay.
        }
    }

    /**
     * Whether [availableBytes] can be reported: not negative, and not more than [totalBytes] when the total is known
     * (positive).
     */
    internal fun isPlausibleAvailableDiskSpace(availableBytes: Long, totalBytes: Long): Boolean {
        val totalKnown = totalBytes > 0
        val withinTotal = !totalKnown || availableBytes <= totalBytes
        return availableBytes >= 0 && withinTotal
    }

    private fun systemProperty(name: String): String {
        val value = System.getProperty(name, "")
        return value.trim()
    }

    private const val UNAVAILABLE_BYTES = -1L
}
