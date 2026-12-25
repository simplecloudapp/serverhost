package app.simplecloud.serverhost.configurator

import app.simplecloud.serverhost.shared.files.replaceAtomically
import app.simplecloud.serverhost.shared.http.Downloader
import app.simplecloud.serverhost.shared.http.nameInMessages
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.apache.logging.log4j.LogManager
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads remote configurators and keeps each one for [ttl] in memory and on disk in [directory], so a configurator
 * isn't downloaded for every server start and a serverhost restart reuses the copy on disk. When a refresh fails, the
 * older copy on disk is used.
 */
class RemoteConfiguratorCache(
    private val downloader: Downloader,
    private val directory: Path,
    private val ttl: Duration = Duration.ofMinutes(DEFAULT_TTL_MINUTES),
    private val clock: Clock = Clock.systemUTC(),
) {

    private val logger = LogManager.getLogger(RemoteConfiguratorCache::class.java)
    private val entries = ConcurrentHashMap<String, CachedConfiguratorContent>()

    /** The configurator at the HTTP(S) [url]. Throws if it can't be downloaded and no copy of it is on disk. */
    fun load(url: String): String {
        val uri = parseUrl(url)
        require(uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) {
            "Configurator URLs must use HTTP or HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "Configurator URL must include a host" }

        // compute serializes downloads for the same URL, including refreshes.
        val entry = entries.compute(url) { _, cached ->
            when {
                cached != null && clock.instant().isBefore(cached.expiresAt) -> cached
                else -> loadAndShareFailure(uri)
            }
        }
        return requireNotNull(entry).result.getOrThrow()
    }

    // The message doesn't quote [url], and the parser's exception isn't kept as the cause, because both would show the
    // whole URL, whose query may hold a secret such as a token.
    private fun parseUrl(url: String): URI {
        return try {
            URI(url)
        } catch (_: URISyntaxException) {
            throw IllegalArgumentException("A configurator URL is not a valid URL")
        }
    }

    @Suppress("TooGenericExceptionCaught") // whatever fails, the failure is kept like a result
    private fun loadAndShareFailure(uri: URI): CachedConfiguratorContent {
        return try {
            loadFromDiskOrDownload(uri)
        } catch (exception: InterruptedException) {
            Thread.currentThread().interrupt()
            throw exception
        } catch (exception: Exception) {
            // Share failures briefly so an unavailable source is not hit by every server start.
            CachedConfiguratorContent(Result.failure(exception), clock.instant().plus(RETRY_DELAY))
        }
    }

    private fun loadFromDiskOrDownload(uri: URI): CachedConfiguratorContent {
        val digest = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray(UTF_8))
        val file = directory.resolve("${HexFormat.of().formatHex(digest)}.yml")
        val diskCopy = readDiskCopy(file)
        val now = clock.instant()
        return when {
            diskCopy == null -> download(uri, file)

            now.isBefore(
                diskCopy.expiresAt,
            ) -> CachedConfiguratorContent(Result.success(diskCopy.content), diskCopy.expiresAt)

            else -> refresh(uri, file, diskCopy)
        }
    }

    private fun readDiskCopy(file: Path): DiskCopy? {
        if (!Files.isRegularFile(file)) return null

        val downloadedAt = Files.getLastModifiedTime(file).toInstant()
        val content = Files.readString(file)
        return DiskCopy(content, downloadedAt, downloadedAt.plus(ttl))
    }

    /** Downloads [uri] again; if that fails, keeps using [staleCopy] and tries again after [RETRY_DELAY]. */
    private fun refresh(uri: URI, file: Path, staleCopy: DiskCopy): CachedConfiguratorContent {
        return try {
            download(uri, file)
        } catch (exception: IOException) {
            useStaleCopy(uri, staleCopy, exception)
        } catch (exception: IllegalArgumentException) {
            useStaleCopy(uri, staleCopy, exception)
        }
    }

    private fun useStaleCopy(uri: URI, staleCopy: DiskCopy, exception: Exception): CachedConfiguratorContent {
        val now = clock.instant()
        val age = Duration.between(staleCopy.downloadedAt, now)
        val shownUrl = nameInMessages(uri)
        logger.warn(
            "Could not refresh the configurator {}, using the copy downloaded {} minutes ago: {}",
            shownUrl,
            age.toMinutes(),
            exception.message,
        )
        return CachedConfiguratorContent(Result.success(staleCopy.content), now.plus(RETRY_DELAY))
    }

    private fun download(uri: URI, file: Path): CachedConfiguratorContent {
        val content = downloader.downloadBytes(uri.toString(), MAX_CONFIGURATOR_BYTES).toString(UTF_8)
        require(content.isNotBlank()) { "Remote configurator from ${nameInMessages(uri)} is empty" }

        val downloadedAt = clock.instant()
        writeDiskCopy(file, content, downloadedAt)
        return CachedConfiguratorContent(Result.success(content), downloadedAt.plus(ttl))
    }

    // Without the user info, query and fragment, which may hold a secret such as a token.
    private fun nameInMessages(uri: URI): String = uri.toString().toHttpUrl().nameInMessages()

    /** Writes [content] to [file] through a temporary file, so a reader never sees a partial copy. */
    private fun writeDiskCopy(file: Path, content: String, downloadedAt: Instant) {
        Files.createDirectories(directory)
        val temporaryFile = Files.createTempFile(directory, "configurator-", ".tmp")
        try {
            Files.writeString(temporaryFile, content)
            Files.setLastModifiedTime(temporaryFile, FileTime.from(downloadedAt))
            replaceAtomically(temporaryFile, file)
        } finally {
            Files.deleteIfExists(temporaryFile)
        }
    }

    /** A configurator's copy on disk; the file's modification time is when it was downloaded. */
    private data class DiskCopy(val content: String, val downloadedAt: Instant, val expiresAt: Instant)

    private companion object {
        private const val MAX_CONFIGURATOR_BYTES = 4L * 1024 * 1024
        private const val DEFAULT_TTL_MINUTES = 10L
        private val RETRY_DELAY = Duration.ofSeconds(30)
    }
}
