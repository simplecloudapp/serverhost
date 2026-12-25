package app.simplecloud.serverhost.runtime.minecraft

import app.simplecloud.serverhost.shared.http.Downloader
import org.apache.commons.io.FilenameUtils
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Finds or downloads the server files of blueprints into the cache. Create one per runtime and share it, so a file is
 * not downloaded twice at the same time; different files download at the same time.
 *
 * A download is cached as `servers/<NAME>_<hash>.<extension>`: the readable name comes from the file name and query
 * of the URL, the hash from the whole URL, so files with the same name from different hosts or paths are kept apart.
 * A local path or `file:` URL is not downloaded: an absolute one is used as it is, a relative one is resolved below
 * `servers` in the cache. A binary `.tar.gz` or a Java `.zip`, downloaded or local, is unpacked into
 * `servers/<archive file name>_<content hash>.unpacked`.
 */
class ServerVersionLoader(
    private val downloader: Downloader,
) {

    // One lock per cache file or unpacked folder, so each is downloaded or unpacked once while others are at the same
    // time.
    private val cacheLocks = ConcurrentHashMap<File, ReentrantLock>()

    /** The server jar at [serverUriString], downloaded into the cache below [cachePath] unless it is there already. */
    fun findOrDownloadServerJar(cachePath: Path, serverUriString: String): File {
        return findOrDownloadServerFile(cachePath, serverUriString, expectedExtension = "jar")
    }

    /** Whether [serverUriString] names a Java server's `.zip`, for [findOrDownloadJavaServerArchive], and not a jar. */
    fun isJavaServerArchive(serverUriString: String): Boolean {
        return JavaServerArchive.isArchive(serverPathOf(serverUriString))
    }

    /**
     * The Java server in the `.zip` at [serverUriString], found or downloaded like [findOrDownloadServerJar] and
     * unpacked into the cache, once for each content; see [JavaServerArchive].
     */
    fun findOrDownloadJavaServerArchive(cachePath: Path, serverUriString: String): UnpackedJavaServer {
        val archive = findOrDownloadServerFile(cachePath, serverUriString, expectedExtension = null)
        require(archive.isFile) { "Server archive does not exist: ${archive.absolutePath}" }
        val directory = unpackOnce(archive.toPath(), cachePath.resolve("servers"), JavaServerArchive::unpack)
        return JavaServerArchive.read(directory)
    }

    /**
     * The server binary at [serverUriString], found or downloaded like [findOrDownloadServerJar]. A plain binary is
     * made executable if it isn't. A `.tar.gz` is unpacked into the cache, once for each content, and gives its
     * executable and libraries; see [BinaryArchive].
     */
    fun findOrDownloadServerBinary(cachePath: Path, serverUriString: String): ServerBinary {
        val file = findOrDownloadServerFile(cachePath, serverUriString, expectedExtension = null)
        require(file.isFile) { "Server binary does not exist: ${file.absolutePath}" }
        // The URL tells an archive, since a download's cache file name ends in `.TAR_<hash>.gz`.
        val isArchive = BinaryArchive.isArchive(serverPathOf(serverUriString))
        return when {
            isArchive -> {
                val directory = unpackOnce(file.toPath(), cachePath.resolve("servers"), BinaryArchive::unpack)
                BinaryArchive.read(directory)
            }

            else -> ServerBinary(makeExecutable(file))
        }
    }

    private fun makeExecutable(binary: File): Path {
        if (!binary.canExecute()) {
            val executableSet = binary.setExecutable(true, false)
            require(executableSet && binary.canExecute()) {
                "Failed to make server binary executable: ${binary.absolutePath}"
            }
        }
        return binary.toPath()
    }

    // Returns the folder [archive] is unpacked into. It is named by the archive's content as well as its name, so an
    // archive that changed in place, as a local one can, is unpacked again.
    private fun unpackOnce(archive: Path, serversDirectory: Path, unpack: (Path, Path) -> Unit): Path {
        val contentHash = fileHash(archive)
        val directoryName = "${archive.fileName}_$contentHash$UNPACKED_SUFFIX"
        val directory = serversDirectory.resolve(directoryName)
        val lock = cacheLocks.computeIfAbsent(directory.toFile()) { ReentrantLock() }
        lock.withLock {
            if (!Files.isDirectory(directory)) {
                unpackInto(archive, directory, unpack)
            }
        }
        return directory
    }

    // Unpacks into a folder of its own first, so a failed unpack leaves nothing a later start would take as unpacked.
    private fun unpackInto(archive: Path, directory: Path, unpack: (Path, Path) -> Unit) {
        val temporaryName = directory.fileName.toString() + ".tmp"
        val unpacking = directory.resolveSibling(temporaryName)
        unpacking.toFile().deleteRecursively()
        try {
            unpack(archive, unpacking)
            Files.move(unpacking, directory, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            unpacking.toFile().deleteRecursively()
        }
    }

    private fun findOrDownloadServerFile(cachePath: Path, serverUriString: String, expectedExtension: String?): File {
        val serverUri = URI.create(serverUriString)
        val serversDirectory = cachePath.resolve("servers")
        val local = serverUri.scheme == null || serverUri.scheme == "file"
        return when {
            local -> resolveLocalServerFile(serversDirectory, serverUri)

            else -> {
                val fileName = cacheFileName(serverUri, serverUriString, expectedExtension)
                downloadOnce(serverUriString, serversDirectory.resolve(fileName).toFile())
            }
        }
    }

    private fun downloadOnce(url: String, file: File): File {
        val lock = cacheLocks.computeIfAbsent(file) { ReentrantLock() }
        lock.withLock {
            if (!file.exists()) {
                downloader.download(url, file)
            }
        }
        return file
    }

    private companion object {
        /** Hex digits of a SHA-256 in a cache file name: 128 bits. */
        const val HASH_LENGTH = 32

        /** Ends the name of the folder an archive is unpacked into. */
        const val UNPACKED_SUFFIX = ".unpacked"

        /** Characters of the URL that are replaced in a cache file name, which includes path separators. */
        val UNSAFE_FILE_NAME_CHARACTERS = Regex("[^A-Z0-9._-]")

        /** The path of [serverUri]. An opaque `file:paper.jar` has no path, only a scheme-specific part. */
        fun pathOf(serverUri: URI): String = serverUri.path ?: serverUri.schemeSpecificPart

        /** The path of [serverUriString], whose end tells an archive. */
        fun serverPathOf(serverUriString: String): Path {
            val serverUri = URI.create(serverUriString)
            return Path.of(pathOf(serverUri))
        }

        /** The file of a local path or `file:` URL. */
        fun resolveLocalServerFile(serversDirectory: Path, serverUri: URI): File {
            val path = pathOf(serverUri)
            return when {
                path.startsWith("/") -> File(path)
                else -> serversDirectory.resolve(path).toFile()
            }
        }

        /** The name the download of [serverUri] is cached under; see [ServerVersionLoader]. */
        fun cacheFileName(serverUri: URI, serverUriString: String, expectedExtension: String?): String {
            val path = serverUri.path.orEmpty()
            val baseName = FilenameUtils.getBaseName(path)
            val originalExtension = FilenameUtils.getExtension(path)
            val query = serverUri.query.orEmpty()

            val suffix = when {
                query.isEmpty() -> ""
                else -> "_" + query.replace("=", "-").replace("&", "_")
            }

            val fileExtension = when {
                originalExtension.isNotEmpty() -> originalExtension
                expectedExtension != null -> expectedExtension
                else -> "bin"
            }

            val readableName = (baseName + suffix).uppercase().replace(UNSAFE_FILE_NAME_CHARACTERS, "_")
            return "${readableName}_${urlHash(serverUriString)}.$fileExtension"
        }

        fun urlHash(url: String): String {
            val urlBytes = url.toByteArray(StandardCharsets.UTF_8)
            val digest = MessageDigest.getInstance("SHA-256").digest(urlBytes)
            val hex = HexFormat.of().formatHex(digest)
            return hex.take(HASH_LENGTH)
        }

        /** The SHA-256 of [file]'s content, shortened like [urlHash]. */
        fun fileHash(file: Path): String {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { input ->
                DigestInputStream(input, digest).transferTo(OutputStream.nullOutputStream())
            }
            val hex = HexFormat.of().formatHex(digest.digest())
            return hex.take(HASH_LENGTH)
        }
    }
}
