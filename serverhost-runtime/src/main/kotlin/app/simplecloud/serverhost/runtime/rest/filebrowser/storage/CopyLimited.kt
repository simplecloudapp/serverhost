package app.simplecloud.serverhost.runtime.rest.filebrowser.storage

import app.simplecloud.serverhost.runtime.rest.RestApiRequestException
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Copies [channel] to [output] and returns how many bytes it copied. Once more than [maxBytes] arrive it stops and
 * refuses the request with 413 and [tooLargeMessage]; what it wrote to [output] until then is the caller's to delete.
 */
internal suspend fun copyLimited(
    channel: ByteReadChannel,
    output: OutputStream,
    maxBytes: Long,
    tooLargeMessage: String,
): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    val copiedBytes = AtomicLong()
    do {
        val read = channel.readAvailable(buffer, 0, buffer.size)
        val endOfInput = read == -1
        if (!endOfInput) {
            val copied = copiedBytes.addAndGet(read.toLong())
            if (copied > maxBytes) {
                throw RestApiRequestException(tooLargeMessage, HttpStatusCode.PayloadTooLarge)
            }
            output.write(buffer, 0, read)
        }
    } while (!endOfInput)
    return copiedBytes.get()
}
