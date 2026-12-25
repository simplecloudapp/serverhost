package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import io.ktor.http.ContentType
import io.ktor.http.content.OutgoingContent
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * The bytes of an already open [file], in full or in the ranges a request asks for (PartialContent answers `Range`
 * requests for this kind of content). Ktor's file responses open the file by its path when they send it; a download
 * sends the file that was opened when it was checked for secrets.
 */
internal class OpenFileContent(
    private val file: FileChannel,
    private val ioDispatcher: CoroutineDispatcher,
) : OutgoingContent.ReadChannelContent() {

    override val contentType: ContentType = ContentType.Application.OctetStream

    override val contentLength: Long = file.size()

    override fun readFrom(): ByteReadChannel = readFrom(0..<contentLength)

    override fun readFrom(range: LongRange): ByteReadChannel {
        val writerJob = CoroutineScope(ioDispatcher).writer {
            copyRange(range, channel)
        }
        return writerJob.channel
    }

    private suspend fun copyRange(range: LongRange, output: ByteWriteChannel) {
        val buffer = ByteBuffer.allocate(BUFFER_SIZE)
        for (chunkStart in range step BUFFER_SIZE.toLong()) {
            val chunkLength = minOf(BUFFER_SIZE.toLong(), range.last - chunkStart + 1).toInt()
            buffer.clear()
            buffer.limit(chunkLength)
            readFully(buffer, chunkStart)
            buffer.flip()
            output.writeFully(buffer)
        }
    }

    // Reads at an explicit position, so that the reads of several ranges don't share the channel's position.
    private fun readFully(buffer: ByteBuffer, position: Long) {
        while (buffer.hasRemaining()) {
            val read = file.read(buffer, position + buffer.position())
            if (read == -1) {
                throw EOFException("The file became shorter than it was when it was opened")
            }
        }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
