package app.simplecloud.serverhost.runtime.launcher

import org.apache.logging.log4j.LogManager
import java.io.File
import java.net.JarURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.jar.JarEntry
import java.util.jar.JarFile

object ResourceExtractor {

    private val logger = LogManager.getLogger(ResourceExtractor::class.java)

    /**
     * Copies the resource directory [resourcePath] of [classLoader], the serverhost's own by default, to [targetPath]
     * if [targetPath] doesn't exist yet. An existing target directory is left as it is, even when bundled files are
     * missing from it.
     */
    fun extractResourceDirectoryIfMissing(
        resourcePath: String,
        targetPath: Path,
        classLoader: ClassLoader = ResourceExtractor::class.java.classLoader,
    ) {
        val targetDirectory = targetPath.toFile()
        if (targetDirectory.exists()) {
            logger.debug("Skipping extraction of $resourcePath - target directory already exists: $targetPath")
            return
        }

        val resourceUrl = classLoader.getResource(resourcePath)
        if (resourceUrl == null) {
            logger.warn("Resource directory not found: $resourcePath")
            return
        }

        logger.info("Extracting resources from $resourcePath to $targetPath")
        when (resourceUrl.protocol) {
            "jar" -> extractFromJar(resourceUrl, resourcePath, targetDirectory)
            "file" -> extractFromFileSystem(File(resourceUrl.toURI()), targetDirectory)
            else -> logger.warn("Unsupported resource protocol: ${resourceUrl.protocol}")
        }
    }

    private fun extractFromJar(resourceUrl: URL, resourcePath: String, targetDirectory: File) {
        val connection = resourceUrl.openConnection()
        val jarConnection = connection as JarURLConnection
        val jarFile = jarConnection.jarFile
        val prefix = "$resourcePath/"
        val entries = jarFile.entries().asSequence()
        val fileEntries = entries.filter { entry -> isFileUnder(entry, prefix) }
        for (entry in fileEntries) {
            val relativePath = entry.name.removePrefix(prefix)
            copyJarEntry(jarFile, entry, File(targetDirectory, relativePath))
        }
    }

    private fun isFileUnder(entry: JarEntry, prefix: String): Boolean =
        !entry.isDirectory && entry.name.startsWith(prefix)

    private fun copyJarEntry(jarFile: JarFile, entry: JarEntry, targetFile: File) {
        targetFile.parentFile.mkdirs()
        jarFile.getInputStream(entry).use { input ->
            Files.copy(input, targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        logger.debug("Extracted: ${entry.name}")
    }

    private fun extractFromFileSystem(sourceDirectory: File, targetDirectory: File) {
        if (!sourceDirectory.isDirectory) {
            logger.warn("Source is not a directory: $sourceDirectory")
            return
        }

        val sourceFiles = sourceDirectory.walkTopDown().filter(File::isFile)
        for (sourceFile in sourceFiles) {
            val relativePath = sourceFile.relativeTo(sourceDirectory).path
            copyFile(sourceFile, File(targetDirectory, relativePath))
        }
    }

    private fun copyFile(sourceFile: File, targetFile: File) {
        targetFile.parentFile.mkdirs()
        sourceFile.copyTo(targetFile, overwrite = true)
        logger.debug("Copied: $sourceFile")
    }
}
