package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.shared.http.Downloader
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.jar.JarFile

/** Creates a missing config file from its defaults, before a configurator operation merges its data into it. */
object ConfiguratorDefaults {

    private const val MAX_DEFAULTS_BYTES = 4L * 1024 * 1024

    /**
     * Creates [file] from [defaults] if it doesn't exist: from the server jar's entry if [defaults] names one and
     * [jarProvider] finds a jar, otherwise downloaded from the URL of [defaults].
     */
    fun createIfMissing(
        file: File,
        defaults: ConfigDefaults,
        downloader: Downloader,
        jarProvider: () -> File? = { null },
    ) {
        if (file.exists()) return

        val jarEntry = defaults.jarEntry
        val jar = when (jarEntry) {
            null -> null
            else -> jarProvider()
        }
        val content = when {
            jar != null && jarEntry != null -> readJarEntry(jar, jarEntry)
            else -> downloadDefaults(file, defaults, downloader)
        }
        Files.createDirectories(file.absoluteFile.parentFile.toPath())
        Files.write(file.toPath(), content, CREATE_NEW)
    }

    private fun readJarEntry(jar: File, entryName: String): ByteArray =
        JarFile(jar).use { archive -> readEntry(archive, entryName, jar.name) }

    private fun readEntry(archive: JarFile, entryName: String, jarName: String): ByteArray {
        val entry = requireNotNull(archive.getJarEntry(entryName)) {
            "Default configuration '$entryName' is missing from $jarName"
        }
        return archive.getInputStream(entry).use { input -> input.readAllBytes() }
    }

    private fun downloadDefaults(file: File, defaults: ConfigDefaults, downloader: Downloader): ByteArray {
        val url = requireNotNull(defaults.url) {
            "Default configuration for ${file.name} requires a server jar or a URL"
        }
        return downloader.downloadBytes(url, MAX_DEFAULTS_BYTES)
    }
}
