package app.simplecloud.serverhost.runtime.process.java

import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * The Java installations found by the last discovery. Discovery runs `java -version` for every JDK it finds, so it
 * only runs on [refresh]; lookups read the last result, also while a refresh is running. The one exception is a
 * cached JDK that is gone, e.g. a Homebrew JDK replaced by an upgrade: its lookup discovers the JDKs again.
 *
 * @param detectInstallations discovers the installed JDKs, usually [JavaVersionDetector.detectAllJavaVersions]
 */
class JavaInstallationCache(
    private val detectInstallations: () -> List<JavaInstallation>,
) {
    private val discovery = AtomicReference(Discovery(installations = emptyList(), detected = emptyList()))

    /**
     * Discovers the installed JDKs again and replaces the cached ones. Discovery leaves out a JDK whose `java -version`
     * fails, also when it only timed out under load; such a JDK, still on disk, stays for this one refresh, so it
     * doesn't vanish on a single slow run. If discovery throws, the previous result stays.
     */
    fun refresh() {
        val detected = detectInstallations()
        val previouslyDetected = discovery.get().detected
        val missedOnce = previouslyDetected.filter { previous -> isMissedButStillOnDisk(previous, detected) }
        discovery.set(Discovery(installations = detected + missedOnce, detected = detected))
    }

    private fun isMissedButStillOnDisk(previous: JavaInstallation, detected: List<JavaInstallation>): Boolean {
        val detectedAgain = detected.any { it.executablePath == previous.executablePath }
        val stillOnDisk = File(previous.executablePath).exists()
        return !detectedAgain && stillOnDisk
    }

    /**
     * The first cached JDK of [majorVersion]. If its `java` is gone, the JDKs are discovered again first, which takes
     * as long as a [refresh].
     */
    fun findFirstJavaOrRediscover(majorVersion: String): JavaInstallation? {
        val cached = findCachedJava(majorVersion)
        return when {
            cached == null || File(cached.executablePath).exists() -> cached

            else -> {
                refresh()
                findCachedJava(majorVersion)
            }
        }
    }

    fun availableMajorVersions(): List<Int> {
        val majorVersions = discovery.get().installations.mapNotNull { extractMajorVersion(it.version).toIntOrNull() }
        val validMajorVersions = majorVersions.filter { it > 0 }
        return validMajorVersions.distinct().sorted()
    }

    private fun findCachedJava(majorVersion: String): JavaInstallation? =
        discovery.get().installations.firstOrNull { extractMajorVersion(it.version) == majorVersion }

    // `1.8.0_462` is Java 8, `21.0.8` and `25-ea` are Java 21 and 25.
    private fun extractMajorVersion(version: String): String = when {
        version.startsWith("1.") -> version.removePrefix("1.").substringBefore('.')
        else -> version.takeWhile { it.isDigit() }
    }

    /**
     * @param installations what lookups use
     * @param detected what the last discovery found, without the installations kept from the one before
     */
    private data class Discovery(
        val installations: List<JavaInstallation>,
        val detected: List<JavaInstallation>,
    )
}
