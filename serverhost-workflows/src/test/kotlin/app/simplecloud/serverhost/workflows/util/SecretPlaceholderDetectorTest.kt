package app.simplecloud.serverhost.workflows.util

import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.file.Path
import java.util.Collections
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretPlaceholderDetectorTest {

    @Test
    fun `detects environment placeholders across every byte boundary`() {
        val content = "{{ unrelated }} {{{\n\tenv.HOST }}"
        assertTrue(SecretPlaceholderDetector.contains(ByteArrayInputStream(content.toByteArray()), bufferSize = 1))
        assertTrue(SecretPlaceholderDetector.shouldInspect(Path.of("host.txt"), "{{env.X}}".length.toLong()))
    }

    @Test
    fun `copy detection indexes environment variables and preserves bytes`() {
        val content = "host={{ env.HOST }}".toByteArray()
        val output = ByteArrayOutputStream()
        assertTrue(SecretPlaceholderDetector.copyAndDetect(ByteArrayInputStream(content), output))
        assertContentEquals(content, output.toByteArray())
    }

    @Test
    fun `detects placeholders split across read buffers`() {
        val content = "x".repeat(DEFAULT_BUFFER_SIZE - 1) + "{{\n  secrets.API_TOKEN }}"

        assertTrue(
            SecretPlaceholderDetector.contains(ByteArrayInputStream(content.toByteArray())),
        )
    }

    @Test
    fun `ignores non-secret workflow placeholders`() {
        val content = "port={{ runtime.port }}"

        assertFalse(
            SecretPlaceholderDetector.contains(ByteArrayInputStream(content.toByteArray())),
        )
    }

    @Test
    fun `detects an expression after overlapping opening braces`() {
        val content = "{{{ secrets.API_TOKEN }}"

        assertTrue(SecretPlaceholderDetector.contains(ByteArrayInputStream(content.toByteArray())))
    }

    @Test
    fun `accepts every ascii whitespace character supported by secret expressions`() {
        val content = "{{\u000b\u000csecrets.API_TOKEN }}"

        assertTrue(SecretPlaceholderDetector.contains(ByteArrayInputStream(content.toByteArray())))
    }

    @Test
    fun `copy detection preserves every source byte`() {
        val content = byteArrayOf(0, 1, 2) + "{{ secrets.KEY }}".toByteArray() + byteArrayOf(-1, 0)
        val output = ByteArrayOutputStream()

        val detected = SecretPlaceholderDetector.copyAndDetect(ByteArrayInputStream(content), output)

        assertTrue(detected)
        assertContentEquals(content, output.toByteArray())
    }

    @Test
    fun `does not skip large text configuration files`() {
        assertTrue(
            SecretPlaceholderDetector.shouldInspect(Path.of("large-config.yml"), Long.MAX_VALUE),
        )
    }

    @Test
    fun `detection matches the placeholder pattern for random token sequences split into random chunks`() {
        val pattern = Regex("\\{\\{[ \\t\\n\\u000B\\u000C\\r{]*(secrets\\.|env\\.)")
        // The parts of a placeholder are weighted, so that about a third of the inputs contain one.
        val tokens = List(5) { listOf("{{", "secrets.", "env.") }.flatten() + listOf(
            "}}", "{", "}", "secrets", "env", ".", " ", "\t", "\n", "\r", "\u000b", "\u000c", "a", "s", "e", "x",
        )
        val random = Random(42)
        val positives = (1..RANDOM_INPUTS).count {
            val text = List(random.nextInt(0, 16)) { tokens[random.nextInt(tokens.size)] }.joinToString("")
            val bytes = text.toByteArray()
            val bufferSize = random.nextInt(1, 8)
            val expected = pattern.containsMatchIn(text)

            val detected = SecretPlaceholderDetector.contains(chunked(bytes, random), bufferSize)
            val copied = ByteArrayOutputStream()
            val detectedWhileCopying = SecretPlaceholderDetector.copyAndDetect(chunked(bytes, random), copied)

            assertEquals(expected, detected, "contains: '$text' with buffer $bufferSize")
            assertEquals(expected, detectedWhileCopying, "copyAndDetect: '$text'")
            assertContentEquals(bytes, copied.toByteArray())
            expected
        }

        assertTrue(positives > RANDOM_INPUTS / 5, "only $positives of $RANDOM_INPUTS inputs contain a placeholder")
        assertTrue(positives < RANDOM_INPUTS * 4 / 5, "$positives of $RANDOM_INPUTS inputs contain a placeholder")
    }

    /**
     * [bytes] as a stream that ends every read at one of a few random chunk boundaries.
     */
    private fun chunked(bytes: ByteArray, random: Random): InputStream {
        val boundaries = List(random.nextInt(0, 6)) { random.nextInt(0, bytes.size + 1) }
        val cuts = (boundaries + 0 + bytes.size).sorted()
        val chunks = cuts.zipWithNext { from, to -> ByteArrayInputStream(bytes, from, to - from) }
        return SequenceInputStream(Collections.enumeration(chunks))
    }

    private companion object {
        const val RANDOM_INPUTS = 20_000
    }
}
