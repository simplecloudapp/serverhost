package app.simplecloud.serverhost.workflows.action.defaults.archive

import app.simplecloud.serverhost.shared.archive.ArchiveType
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.util.SecretCopyIndex
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.logging.log4j.Level
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.core.LogEvent
import org.apache.logging.log4j.core.Logger
import org.apache.logging.log4j.core.appender.AbstractAppender
import org.apache.logging.log4j.core.config.Property
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DecompressActionTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `marks placeholder discovery incomplete after extracting files`() {
        val archive = zip(tempDir.resolve("template.zip"), "config.yml", "token={{ secrets.API_TOKEN }}\n")
        val destination = tempDir.resolve("server")
        val context = context()

        val result = decompress(archive, destination.toString(), context)

        assertTrue(result.success, result.errorMessage)
        assertEquals("token={{ secrets.API_TOKEN }}\n", destination.resolve("config.yml").readText())
        assertTrue(SecretCopyIndex.read(context).incomplete)
    }

    @Test
    fun `extracts to a relative target directory`() {
        val archive = zip(tempDir.resolve("template.zip"), "config.yml", "enabled: true")
        val destination = tempDir.resolve("server")
        val relativeDestination = "./" + Path.of("").toAbsolutePath().relativize(destination)

        val result = decompress(archive, relativeDestination, context())

        assertEquals(ExecutionResult.success(), result)
        assertEquals("enabled: true", destination.resolve("config.yml").readText())
    }

    @Test
    fun `fails on an entry outside of the target directory`() {
        val archives = listOf(
            zip(tempDir.resolve("evil.zip"), "../evil.txt", "evil"),
            tar(tempDir.resolve("evil.tar"), "../evil.txt", "evil"),
            sevenZ(tempDir.resolve("evil.7z"), "../evil.txt", "evil"),
        )
        archives.forEach { archive ->
            val destination = tempDir.resolve("server/extracted")

            val result = decompress(archive, destination.toString(), context())

            assertEquals(
                ExecutionResult.failure("Archive entry is outside of the target directory: ../evil.txt"),
                result,
                archive.fileName.toString(),
            )
            assertFalse(tempDir.resolve("server/evil.txt").exists())
        }
    }

    @Test
    fun `extracts by the archive's content whatever its name says`() {
        val zipNamedTarGz = zip(tempDir.resolve("zip.tar.gz"), "config.yml", "from zip")
        val sevenZNamedZip = sevenZ(tempDir.resolve("seven-z.zip"), "config.yml", "from 7z")
        val tarGzNamedZip = gzip(tar(tempDir.resolve("tar-gz.tar"), "config.yml", "from tar.gz"), "tar-gz.zip")
        val tarWithoutExtension = tar(tempDir.resolve("tar-without-extension"), "config.yml", "from tar")
        val expectedContents = mapOf(
            zipNamedTarGz to "from zip",
            sevenZNamedZip to "from 7z",
            tarGzNamedZip to "from tar.gz",
            tarWithoutExtension to "from tar",
        )

        for ((archive, expectedContent) in expectedContents) {
            val destination = tempDir.resolve("server-${archive.fileName}")

            val result = decompress(archive, destination.toString(), context())

            assertTrue(result.success, "${archive.fileName}: ${result.errorMessage}")
            assertEquals(expectedContent, destination.resolve("config.yml").readText(), archive.fileName.toString())
        }
    }

    @Test
    fun `warns only when the content is another format than the name says`() {
        val zipNamedTarGz = zip(tempDir.resolve("zip.tar.gz"), "config.yml", "from zip")
        val zipNamedZip = zip(tempDir.resolve("zip.zip"), "config.yml", "from zip")

        val mismatchWarnings = captureWarnings { decompress(zipNamedTarGz, tempDir.resolve("a").toString(), context()) }
        val matchWarnings = captureWarnings { decompress(zipNamedZip, tempDir.resolve("b").toString(), context()) }

        assertEquals(1, mismatchWarnings.size, mismatchWarnings.toString())
        assertContains(mismatchWarnings.single(), "is a ZIP archive, not what its name says")
        assertEquals(emptyList(), matchWarnings)
    }

    @Test
    fun `fails for content that is no archive it reads`() {
        val notAnArchive = tempDir.resolve("notes.zip")
        notAnArchive.writeText("just text")

        val result = decompress(notAnArchive, tempDir.resolve("server").toString(), context())

        assertEquals(ExecutionResult.failure("Unsupported archive format: notes.zip"), result)
    }

    // The warnings ArchiveType, which detects the format for DecompressAction, logs while [block] runs.
    private fun captureWarnings(block: () -> Unit): List<String> {
        val logger = LogManager.getLogger(ArchiveType::class.java) as Logger
        val appender = WarningAppender()
        appender.start()
        logger.addAppender(appender)
        try {
            block()
            return appender.messages.toList()
        } finally {
            logger.removeAppender(appender)
            appender.stop()
        }
    }

    private class WarningAppender : AbstractAppender("warnings", null, null, true, Property.EMPTY_ARRAY) {
        val messages = CopyOnWriteArrayList<String>()

        override fun append(event: LogEvent) {
            if (event.level == Level.WARN) {
                messages.add(event.message.formattedMessage)
            }
        }
    }

    // Compresses [file] with gzip into a sibling named [name].
    private fun gzip(file: Path, name: String): Path {
        val compressed = file.resolveSibling(name)
        GZIPOutputStream(Files.newOutputStream(compressed)).use { gzip -> Files.copy(file, gzip) }
        return compressed
    }

    private fun zip(archive: Path, name: String, content: String): Path {
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
        return archive
    }

    private fun tar(archive: Path, name: String, content: String): Path {
        TarArchiveOutputStream(Files.newOutputStream(archive)).use { tar ->
            val bytes = content.toByteArray()
            tar.putArchiveEntry(TarArchiveEntry(name).also { it.size = bytes.size.toLong() })
            tar.write(bytes)
            tar.closeArchiveEntry()
        }
        return archive
    }

    private fun sevenZ(archive: Path, name: String, content: String): Path {
        SevenZOutputFile(archive.toFile()).use { sevenZ ->
            sevenZ.putArchiveEntry(SevenZArchiveEntry().also { it.name = name })
            sevenZ.write(content.toByteArray())
            sevenZ.closeArchiveEntry()
        }
        return archive
    }

    private fun decompress(archive: Path, destination: String, context: WorkflowContext): ExecutionResult {
        val parameters = BasicConfigurationNode.root().also {
            it.node("from").set(archive.toString())
            it.node("to").set(destination)
        }
        val step = WorkflowStepConfig("decompress", "simplecloud/decompress", with = parameters)
        return DecompressAction().execute(step, parameters, context)
    }

    private fun context(): WorkflowContext = WorkflowContext(
        WorkflowExecutor(emptyList()),
        WorkflowConfig(name = "decompress-test"),
        BasicConfigurationNode.root(),
    )
}
