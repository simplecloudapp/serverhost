package app.simplecloud.serverhost.runtime.server.deployment.wrapper

import app.simplecloud.serverhost.runtime.launcher.AppVersion
import app.simplecloud.serverhost.runtime.process.Platform
import app.simplecloud.serverhost.runtime.process.runAndReadOutput
import org.apache.logging.log4j.LogManager
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipInputStream
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration.Companion.seconds

/**
 * Extracts the platform-specific start wrapper binary.
 *
 * The wrapper is extracted from a bundled zip file containing binaries for all supported platforms. Once extracted,
 * binaries are cached in the filesystem to avoid repeated extraction. Each serverhost version extracts into its own
 * cache directory, named by the version and a checksum of the zip, so an updated serverhost, or a local build with a
 * release's version, uses its own wrapper; the other directories are deleted. Servers run copies in their server
 * directories, never the cached files.
 *
 * The zip holds the platforms `serverhost-start-wrapper/Makefile` builds, listed in [SUPPORTED_PLATFORMS].
 *
 * The serverhost has one extractor, in its [ServerStartWrapper]; the extractions of one extractor run one at a time.
 */
class StartWrapperExtractor {

    // This serverhost's version and the first CHECKSUM_LENGTH hex digits of the zip's SHA-256. Hashing reads the whole
    // zip, so it runs once, at the first extraction, not when the serverhost starts: a serverhost built without the zip
    // still starts, and only its server starts fail. A failed attempt is tried again at the next extraction.
    private val cacheDirectoryName: String by lazy { "$runtimeVersion-${hashBundledZip()}" }

    private fun cleanupOldVersions(baseCacheDir: Path) {
        if (!baseCacheDir.exists()) return

        val entries = try {
            baseCacheDir.listDirectoryEntries()
        } catch (e: IOException) {
            logger.warn("Failed to cleanup old wrapper versions: {}", e.message)
            return
        }
        for (entry in entries) {
            if (entry.isDirectory() && entry.name != cacheDirectoryName) {
                deleteVersionDirectory(entry)
            }
        }
    }

    // Deletes the files of another version's directory, then the directory once it is empty.
    private fun deleteVersionDirectory(versionDir: Path) {
        try {
            val files = versionDir.listDirectoryEntries()
            for (file in files) {
                deleteFile(file)
            }
            val remainingFiles = versionDir.listDirectoryEntries()
            if (remainingFiles.isEmpty()) {
                Files.deleteIfExists(versionDir)
                logger.debug("Removed old version directory: {}", versionDir)
            }
        } catch (e: IOException) {
            logger.warn("Failed to cleanup directory {}: {}", versionDir, e.message)
        }
    }

    private fun deleteFile(file: Path) {
        try {
            Files.deleteIfExists(file)
            logger.debug("Deleted old wrapper: {}", file)
        } catch (e: IOException) {
            logger.debug("Failed to delete {}: {}", file, e.message)
        }
    }

    /**
     * The wrapper binary for [target], extracted into `<cache>/start-wrapper/<version>-<checksum>/` once.
     */
    fun extractWrapper(cachePath: Path, target: Platform): Path {
        val os = target.os
        val platform = "$os-${target.architecture}"
        return extractOrReuseWrapper(cachePath, os, platform)
    }

    @Synchronized
    private fun extractOrReuseWrapper(cachePath: Path, os: String, platform: String): Path {
        val baseCacheDir = cachePath.resolve("start-wrapper")
        cleanupOldVersions(baseCacheDir)
        val cacheDir = baseCacheDir.resolve(cacheDirectoryName)
        Files.createDirectories(cacheDir)

        val wrapperFile = cacheDir.resolve(buildBinaryFileName(platform))

        if (Files.exists(wrapperFile)) {
            return wrapperFile
        }

        return extractWrapperBinary(platform, os, wrapperFile)
    }

    private fun extractWrapperBinary(platform: String, os: String, wrapperFile: Path): Path {
        try {
            extractBinaryFromZip(platform, wrapperFile)
            setExecutablePermissions(wrapperFile)
            signBinaryIfMacOS(wrapperFile, os)
            return wrapperFile
        } catch (e: Exception) {
            logger.error("Failed to extract wrapper: {}", e.message)
            throw e
        }
    }

    private fun buildBinaryFileName(platform: String): String = "$BINARY_PREFIX$platform"

    private fun hashBundledZip(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        openBundledZip().use { stream ->
            DigestInputStream(stream, digest).use { digestStream ->
                digestStream.transferTo(OutputStream.nullOutputStream())
            }
        }
        val checksum = HexFormat.of().formatHex(digest.digest())
        return checksum.take(CHECKSUM_LENGTH)
    }

    private fun openBundledZip(): InputStream {
        val resourceName = "$RESOURCE_PATH/$ZIP_FILE_NAME"
        return javaClass.getResourceAsStream(resourceName)
            ?: throw IOException("The start wrapper zip $resourceName is missing from this serverhost's jar")
    }

    private fun extractBinaryFromZip(platform: String, targetPath: Path) {
        val resourceStream = openBundledZip()
        val binaryName = buildBinaryFileName(platform)
        val tempPath = targetPath.resolveSibling("${targetPath.fileName}.${System.nanoTime()}.tmp")

        try {
            resourceStream.use { stream ->
                ZipInputStream(stream).use { zipStream ->
                    val binaryFound = moveToEntry(zipStream, binaryName)
                    if (!binaryFound) {
                        throw IOException("The start wrapper zip has no binary for the platform '$platform'")
                    }
                    FileOutputStream(tempPath.toFile()).use { output ->
                        zipStream.copyTo(output)
                    }
                }
            }

            Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tempPath)
        }
    }

    // Reads entries until [zipStream] is at the entry [name], so that entry is read next; `false` if there is none.
    private tailrec fun moveToEntry(zipStream: ZipInputStream, name: String): Boolean {
        val entry = zipStream.nextEntry
        return when {
            entry == null -> false
            entry.name == name -> true
            else -> moveToEntry(zipStream, name)
        }
    }

    private fun setExecutablePermissions(file: Path) {
        try {
            Files.setPosixFilePermissions(
                file,
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
            )
        } catch (e: UnsupportedOperationException) {
            file.toFile().setExecutable(true)
        }
    }

    // An unsigned wrapper may still run, so a failed signature is only logged.
    private fun signBinaryIfMacOS(file: Path, os: String) {
        if (os != "darwin") return

        val result = try {
            runAndReadOutput(listOf("codesign", "-s", "-", "-f", file.toString()), CODESIGN_TIMEOUT)
        } catch (e: IOException) {
            logger.warn("Failed to code sign wrapper on macOS: {}", e.message)
            return
        }
        if (result.exitCode != 0) {
            logger.warn(
                "Failed to code sign wrapper on macOS (exit code {}): {}",
                result.exitCode,
                result.output.trim(),
            )
        }
    }

    companion object {
        /**
         * The platforms in the zip, as `serverhost-start-wrapper/Makefile` builds them for releases.
         */
        const val SUPPORTED_PLATFORMS = "Supported platforms:\n- Linux (amd64, arm64)\n- macOS (amd64, arm64)"

        private val logger = LogManager.getLogger(StartWrapperExtractor::class.java)

        private const val RESOURCE_PATH = "/start-wrapper"
        private const val ZIP_FILE_NAME = "start-wrapper-all.zip"
        private const val BINARY_PREFIX = "start-wrapper-"
        private val CODESIGN_TIMEOUT = 30.seconds
        private const val CHECKSUM_LENGTH = 12

        private val runtimeVersion: String = resolveRuntimeVersion(AppVersion.CURRENT)

        private fun resolveRuntimeVersion(appVersion: String?): String = when (appVersion) {
            null -> {
                logger.warn(
                    "Application version could not be determined. " +
                        "Wrapper binaries will be re-extracted on every restart. " +
                        "Set Implementation-Version in JAR manifest, -Dapp.version system property, " +
                        "or APP_VERSION environment variable to enable persistent caching.",
                )
                "runtime-${System.currentTimeMillis()}"
            }

            else -> appVersion
        }
    }
}
