package app.simplecloud.serverhost.workflows.util

import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/**
 * Detects the ASCII prefix of a `{{ secrets.<key> }}` or `{{ env.<key> }}` expression without
 * decoding or buffering a complete file. Detection can run in the same pass as
 * a file copy, avoiding another read during server preparation.
 */
object SecretPlaceholderDetector {

    fun shouldInspect(path: Path, size: Long = Files.size(path)): Boolean =
        size >= MINIMUM_PLACEHOLDER_BYTES && isPotentialTextFile(path)

    fun isPotentialTextFile(path: Path): Boolean {
        val fileName = path.fileName?.toString().orEmpty()
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase(Locale.ROOT)
        return extension !in BINARY_FILE_EXTENSIONS
    }

    fun contains(path: Path, size: Long = Files.size(path)): Boolean = Files.newInputStream(path).use { input ->
        contains(input, bufferSize(size))
    }

    /**
     * Whether [input] contains a placeholder; stops reading at the first one.
     */
    fun contains(input: InputStream, bufferSize: Int = DEFAULT_BUFFER_SIZE): Boolean =
        scanUntilFound(input, ByteArray(bufferSize), SecretPlaceholderScan.NOTHING_SEEN).found

    /**
     * Copies all of [input] to [output] and returns whether it contained a placeholder.
     */
    fun copyAndDetect(input: InputStream, output: OutputStream): Boolean =
        copyAndScan(input, output, ByteArray(DEFAULT_BUFFER_SIZE), SecretPlaceholderScan.NOTHING_SEEN).found

    /**
     * Reads [input] into [buffer] chunk by chunk and scans each chunk before reading the next, until a placeholder
     * is found or [input] ends. Tail recursive, so the compiler turns it into a loop; a plain loop would need a `var`
     * for the scan.
     */
    private tailrec fun scanUntilFound(
        input: InputStream,
        buffer: ByteArray,
        scan: SecretPlaceholderScan,
    ): SecretPlaceholderScan {
        if (scan.found) return scan
        val read = input.read(buffer)
        return when {
            read < 0 -> scan
            else -> scanUntilFound(input, buffer, scan.accept(buffer, read))
        }
    }

    /**
     * Reads [input] into [buffer] chunk by chunk, writes each chunk to [output] and scans it before reading the next.
     * Tail recursive like [scanUntilFound].
     */
    private tailrec fun copyAndScan(
        input: InputStream,
        output: OutputStream,
        buffer: ByteArray,
        scan: SecretPlaceholderScan,
    ): SecretPlaceholderScan {
        val read = input.read(buffer)
        return when {
            read < 0 -> scan

            else -> {
                output.write(buffer, 0, read)
                copyAndScan(input, output, buffer, scan.accept(buffer, read))
            }
        }
    }

    private fun bufferSize(size: Long): Int = when {
        size >= LARGE_FILE_BYTES -> LARGE_FILE_BUFFER_BYTES
        else -> DEFAULT_BUFFER_SIZE
    }

    private val BINARY_FILE_EXTENSIONS = setOf(
        "7z", "avi", "bin", "bmp", "class", "dat", "db", "dll", "dylib", "exe", "flac", "gif",
        "gz", "ico", "jar", "jpeg", "jpg", "lock", "m4a", "mca", "mcr", "mov", "mp3", "mp4",
        "nbt", "ogg", "pdf", "png", "rar", "region", "so", "sqlite", "tar", "webm", "webp",
        "wav", "xz", "zip",
    )

    private const val MINIMUM_PLACEHOLDER_BYTES = 9L
    private const val LARGE_FILE_BYTES = 1024L * 1024L
    private const val LARGE_FILE_BUFFER_BYTES = 128 * 1024
}
