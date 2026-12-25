package app.simplecloud.serverhost.shared.http

import app.simplecloud.serverhost.shared.files.replaceAtomically
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Downloads files from URLs that come from outside the serverhost (blueprints, plugins, configurators) through a
 * [GuardedHttpClient]. Follows at most [MAX_REDIRECTS] redirects, checking each hop, and stops at
 * [HttpPolicy.maxDownloadBytes] bytes and after [HttpPolicy.downloadTimeout] for the whole download.
 */
class Downloader(private val httpClient: GuardedHttpClient) {

    private val policy = httpClient.policy

    /**
     * Downloads [url] to [file]. The file is only created once the download completed.
     */
    fun download(url: String, file: File) {
        val target = file.absoluteFile.toPath()
        Files.createDirectories(target.parent)
        // Not Files.createTempFile: that creates owner-only files, and the downloaded file should get the
        // default permissions like any other file, so for example Docker containers can read server jars.
        val temporaryFile = target.resolveSibling("${target.fileName}.${UUID.randomUUID()}.part")
        try {
            Files.newOutputStream(temporaryFile, CREATE_NEW, WRITE).use { output ->
                downloadInto(url, policy.maxDownloadBytes, output)
            }
            replaceAtomically(temporaryFile, target)
        } finally {
            Files.deleteIfExists(temporaryFile)
        }
    }

    /**
     * Downloads [url] into memory. Meant for small files, so the caller sets a tighter size limit.
     */
    fun downloadBytes(url: String, maxBytes: Long): ByteArray {
        val output = ByteArrayOutputStream()
        downloadInto(url, minOf(maxBytes, policy.maxDownloadBytes), output)
        return output.toByteArray()
    }

    // Messages name a URL without its query (see nameInMessages), which may hold a secret such as a token.
    private fun downloadInto(url: String, maxBytes: Long, output: OutputStream) {
        val httpUrl = url.toHttpUrlOrNull() ?: throw HttpTransferException("Invalid download URL")
        val deadline = System.nanoTime() + policy.downloadTimeout.toNanos()
        val response = fetchFollowingRedirects(httpUrl, MAX_REDIRECTS, deadline)
        response.use { readBody(response, maxBytes, output) }
    }

    // Errors name the URL that answered, which differs from the requested one after a redirect.
    private fun readBody(response: Response, maxBytes: Long, output: OutputStream) {
        val url = response.request.url
        val body = successfulBody(url, response)
        try {
            checkSize(url, body.contentLength(), maxBytes)
            body.byteStream().use { input -> copy(url, input, output, maxBytes) }
        } catch (exception: HttpTransferException) {
            throw exception
        } catch (exception: IOException) {
            throw httpClient.failure(url.nameInMessages(), exception)
        }
    }

    /** Requests [url] and every redirect target after it; returns the first response that is no redirect. */
    private fun fetchFollowingRedirects(url: HttpUrl, redirectsLeft: Int, deadline: Long): Response {
        val response = httpClient.execute(request(url), remainingTime(url, deadline), url.nameInMessages())
        if (!response.isRedirect) {
            return response
        }
        val target = response.use { redirectTarget(url, it) }
        if (redirectsLeft == 0) {
            throw HttpTransferException(
                "Download from ${url.nameInMessages()} redirected more than $MAX_REDIRECTS times",
            )
        }
        return fetchFollowingRedirects(target, redirectsLeft - 1, deadline)
    }

    private fun remainingTime(url: HttpUrl, deadline: Long): Duration {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) {
            throw HttpTransferException(
                "Download from ${url.nameInMessages()} did not finish within ${policy.downloadTimeout}",
            )
        }
        return Duration.ofNanos(remaining)
    }

    private fun successfulBody(url: HttpUrl, response: Response): ResponseBody {
        if (!response.isSuccessful) {
            throw HttpTransferException("Failed to download ${url.nameInMessages()}: HTTP ${response.code}")
        }
        return response.body ?: throw HttpTransferException("Download from ${url.nameInMessages()} has no body")
    }

    private fun request(url: HttpUrl): Request {
        return Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
    }

    private fun redirectTarget(url: HttpUrl, response: Response): HttpUrl {
        val location = response.header("Location")
            ?: throw HttpTransferException("Download from ${url.nameInMessages()} redirected without a Location header")
        return url.resolve(location)
            ?: throw HttpTransferException("Download from ${url.nameInMessages()} redirected to an invalid URL")
    }

    private fun copy(url: HttpUrl, input: InputStream, output: OutputStream, maxBytes: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        val copiedBytes = AtomicLong()
        do {
            val read = input.read(buffer)
            val endOfInput = read == -1
            if (!endOfInput) {
                val copied = copiedBytes.addAndGet(read.toLong())
                checkSize(url, copied, maxBytes)
                output.write(buffer, 0, read)
            }
        } while (!endOfInput)
    }

    private fun checkSize(url: HttpUrl, bytes: Long, maxBytes: Long) {
        if (bytes > maxBytes) {
            throw HttpTransferException(
                "Download from ${url.nameInMessages()} is larger than the limit of $maxBytes bytes",
            )
        }
    }

    companion object {
        const val MAX_REDIRECTS: Int = 5

        // Some download hosts reject requests that do not look like they come from a browser.
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Safari/537.36"
    }
}
