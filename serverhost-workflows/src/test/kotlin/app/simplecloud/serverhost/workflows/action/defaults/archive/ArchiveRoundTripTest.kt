package app.simplecloud.serverhost.workflows.action.defaults.archive

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins compressing and extracting archives with [CompressAction] and [DecompressAction].
 */
class ArchiveRoundTripTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `a directory survives compressing and extracting`() {
        for (extension in listOf(".zip", ".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tar.xz", ".txz", ".7z")) {
            assertRoundTrip(extension)
        }
    }

    private fun assertRoundTrip(extension: String) {
        val source = tempDir.resolve("source")
        Files.createDirectories(source.resolve("plugins/example"))
        Files.writeString(source.resolve("server.properties"), "motd=test")
        Files.writeString(source.resolve("plugins/example/config.yml"), "enabled: true")
        Files.writeString(source.resolve("plugins/empty.txt"), "")
        Files.write(source.resolve("plugins/blob.bin"), ByteArray(20_000) { (it % 251).toByte() })
        val archive = tempDir.resolve("out/archive$extension")
        val destination = tempDir.resolve("extracted$extension")

        val compressed = compress(source, archive)
        val extracted = decompress(archive, destination)

        assertEquals(ExecutionResult.success(), compressed, extension)
        assertEquals(ExecutionResult.success(), extracted, extension)
        assertEquals(files(source), files(destination), extension)
        assertEquals("enabled: true", destination.resolve("plugins/example/config.yml").readText())
        assertTrue(
            Files.readAllBytes(source.resolve("plugins/blob.bin"))
                .contentEquals(Files.readAllBytes(destination.resolve("plugins/blob.bin"))),
        )
    }

    @Test
    fun `a single file is stored under its name`() {
        val source = tempDir.resolve("server.properties")
        Files.writeString(source, "motd=test")
        listOf(".zip", ".tar.gz", ".7z").forEach { extension ->
            val archive = tempDir.resolve("archive$extension")
            val destination = tempDir.resolve("extracted$extension")

            compress(source, archive)
            decompress(archive, destination)

            assertEquals(listOf("server.properties"), files(destination), extension)
        }
    }

    // A relative path of one segment has no parent. It is resolved against the working directory.
    @Test
    fun `a relative single file without a parent is stored under its name`() {
        val source = Path.of("compress-relative-${UUID.randomUUID()}.properties")
        Files.writeString(source, "motd=test")
        val archive = tempDir.resolve("archive.zip")
        val destination = tempDir.resolve("extracted")

        val compressed = try {
            compress(source, archive)
        } finally {
            Files.deleteIfExists(source)
        }
        decompress(archive, destination)

        assertTrue(compressed.success, compressed.errorMessage)
        assertEquals(listOf(source.toString()), files(destination))
    }

    @Test
    fun `compressing without replace keeps an existing archive and succeeds`() {
        val source = tempDir.resolve("source.txt")
        Files.writeString(source, "data")
        val archive = tempDir.resolve("archive.zip")
        Files.writeString(archive, "existing")

        val result = compress(source, archive, replace = false)

        assertEquals(ExecutionResult.success(), result)
        assertEquals("existing", archive.readText())
    }

    @Test
    fun `compressing without replace keeps an existing file where a parent directory of the archive would go`() {
        val source = tempDir.resolve("source.txt")
        Files.writeString(source, "data")
        val fileInTheWay = tempDir.resolve("backups")
        Files.writeString(fileInTheWay, "existing")
        val archive = fileInTheWay.resolve("archive.zip")

        val result = compress(source, archive, replace = false)

        assertEquals(ExecutionResult.success(), result)
        assertEquals("existing", fileInTheWay.readText())
    }

    @Test
    fun `compressing to an unknown format fails`() {
        val source = tempDir.resolve("source.txt")
        Files.writeString(source, "data")

        val result = compress(source, tempDir.resolve("archive.rar"))

        assertEquals(ExecutionResult.failure("Unsupported archive format: archive.rar"), result)
    }

    @Test
    fun `compressing a missing path fails`() {
        val missing = tempDir.resolve("missing")

        val result = compress(missing, tempDir.resolve("archive.zip"))

        assertEquals(ExecutionResult.failure("Path does not exist: $missing"), result)
    }

    @Test
    fun `extracting a missing archive fails`() {
        val missing = tempDir.resolve("missing.zip")

        val result = decompress(missing, tempDir.resolve("extracted"))

        assertEquals(ExecutionResult.failure("Archive file does not exist: $missing"), result)
    }

    @Test
    fun `extracting without replace keeps existing files`() {
        val archive = zip("config.yml" to "new", "fresh.yml" to "fresh")
        val destination = tempDir.resolve("extracted")
        Files.createDirectories(destination)
        Files.writeString(destination.resolve("config.yml"), "old")

        val result = decompress(archive, destination, replace = false)

        assertEquals(ExecutionResult.success(), result)
        assertEquals("old", destination.resolve("config.yml").readText())
        assertEquals("fresh", destination.resolve("fresh.yml").readText())
    }

    @Test
    fun `extracting without replace keeps an existing file where a directory would go`() {
        val archive = zip("config/" to "", "config/settings.yml" to "new", "fresh.yml" to "fresh")
        val destination = tempDir.resolve("extracted")
        Files.createDirectories(destination)
        Files.writeString(destination.resolve("config"), "a file")

        val result = decompress(archive, destination, replace = false)

        assertEquals(ExecutionResult.success(), result)
        assertEquals("a file", destination.resolve("config").readText())
        assertEquals("fresh", destination.resolve("fresh.yml").readText())
    }

    @Test
    fun `extracting without replace keeps an existing directory where a file would go`() {
        val archive = zip("plugins" to "a file", "fresh.yml" to "fresh")
        val destination = tempDir.resolve("extracted")
        Files.createDirectories(destination.resolve("plugins"))

        val result = decompress(archive, destination, replace = false)

        assertEquals(ExecutionResult.success(), result)
        assertTrue(Files.isDirectory(destination.resolve("plugins")))
        assertEquals("fresh", destination.resolve("fresh.yml").readText())
    }

    @Test
    fun `extracting without replace keeps an existing file at the destination`() {
        val archive = zip("config.yml" to "new")
        val destination = tempDir.resolve("extracted")
        Files.writeString(destination, "a file")

        val result = decompress(archive, destination, replace = false)

        assertEquals(ExecutionResult.success(), result)
        assertEquals("a file", destination.readText())
    }

    @Test
    fun `extracting with replace overwrites existing files`() {
        val archive = zip("config.yml" to "new")
        val destination = tempDir.resolve("extracted")
        Files.createDirectories(destination)
        Files.writeString(destination.resolve("config.yml"), "old")

        decompress(archive, destination)

        assertEquals("new", destination.resolve("config.yml").readText())
    }

    @Test
    fun `two dots inside an entry name are kept`() {
        val archive = zip("config..yml" to "config")
        val destination = tempDir.resolve("extracted")

        val result = decompress(archive, destination)

        assertEquals(ExecutionResult.success(), result)
        assertEquals("config", destination.resolve("config..yml").readText())
    }

    @Test
    fun `a parent reference that stays inside the destination is resolved`() {
        val archive = zip("sub/../x.yml" to "x")
        val destination = tempDir.resolve("extracted")

        val result = decompress(archive, destination)

        assertEquals(ExecutionResult.success(), result)
        assertEquals("x", destination.resolve("x.yml").readText())
        assertFalse(destination.resolve("sub").exists())
    }

    @Test
    fun `a parent reference that leaves the destination is rejected`() {
        val archive = zip("sub/../../x" to "x")
        val destination = tempDir.resolve("extracted")

        val result = decompress(archive, destination)

        assertEquals(ExecutionResult.failure("Archive entry is outside of the target directory: sub/../../x"), result)
        assertFalse(tempDir.resolve("x").exists())
    }

    @Test
    fun `an absolute entry name is rejected`() {
        val outside = tempDir.resolve("outside.txt")
        val archive = zip(outside.toString() to "x")
        val destination = tempDir.resolve("extracted")

        val result = decompress(archive, destination)

        assertEquals(ExecutionResult.failure("Archive entry is outside of the target directory: $outside"), result)
        assertFalse(outside.exists())
    }

    @Test
    fun `a tar archive stores paths over 100 bytes`() {
        val longName = "a".repeat(LONG_NAME_LENGTH)
        val source = tempDir.resolve("source")
        Files.createDirectories(source.resolve("plugins"))
        Files.writeString(source.resolve("plugins/$longName.yml"), "long")
        for (extension in listOf(".tar", ".tar.gz")) {
            val archive = tempDir.resolve("archive$extension")
            val destination = tempDir.resolve("extracted$extension")

            val compressed = compress(source, archive)
            val extracted = decompress(archive, destination)

            assertEquals(ExecutionResult.success(), compressed, extension)
            assertEquals(ExecutionResult.success(), extracted, extension)
            assertEquals("long", destination.resolve("plugins/$longName.yml").readText(), extension)
        }
    }

    @Test
    fun `a failed replace keeps the existing archive and leaves no temporary file`() {
        val source = tempDir.resolve("source")
        Files.createDirectories(source)
        Files.writeString(source.resolve("server.properties"), "motd=test")
        Files.createSymbolicLink(source.resolve("broken"), tempDir.resolve("missing"))
        val archiveDirectory = tempDir.resolve("out")
        Files.createDirectories(archiveDirectory)
        val archive = archiveDirectory.resolve("archive.zip")
        Files.writeString(archive, "existing")

        val result = compress(source, archive)

        val archiveDirectoryFiles = Files.list(archiveDirectory).use { files -> files.toList() }
        val archiveDirectoryFileNames = archiveDirectoryFiles.map { file -> file.fileName.toString() }
        assertFalse(result.success)
        assertEquals("existing", archive.readText())
        assertEquals(listOf("archive.zip"), archiveDirectoryFileNames)
    }

    @Test
    fun `compressing does not follow links to directories and keeps empty directories`() {
        val outside = tempDir.resolve("outside")
        Files.createDirectories(outside)
        Files.writeString(outside.resolve("secret.txt"), "outside")
        val source = tempDir.resolve("source")
        Files.createDirectories(source.resolve("empty"))
        Files.writeString(source.resolve("server.properties"), "motd=test")
        Files.createSymbolicLink(source.resolve("loop"), source)
        Files.createSymbolicLink(source.resolve("elsewhere"), outside)
        for (extension in listOf(".zip", ".tar.gz", ".7z")) {
            val archive = tempDir.resolve("archive$extension")
            val destination = tempDir.resolve("extracted$extension")

            val compressed = compress(source, archive)
            val extracted = decompress(archive, destination)

            assertEquals(ExecutionResult.success(), compressed, extension)
            assertEquals(ExecutionResult.success(), extracted, extension)
            assertEquals(listOf("server.properties"), files(destination), extension)
            assertTrue(Files.isDirectory(destination.resolve("empty")), extension)
            assertTrue(Files.isDirectory(destination.resolve("loop")), extension)
            assertTrue(Files.isDirectory(destination.resolve("elsewhere")), extension)
        }
    }

    @Test
    fun `compressing stores a link to a file as a copy of the file`() {
        val outside = tempDir.resolve("outside")
        Files.createDirectories(outside)
        Files.writeString(outside.resolve("shared.txt"), "shared")
        val source = tempDir.resolve("source")
        Files.createDirectories(source)
        Files.createSymbolicLink(source.resolve("linked.txt"), outside.resolve("shared.txt"))
        for (extension in listOf(".zip", ".tar.gz", ".7z")) {
            val archive = tempDir.resolve("archive$extension")
            val destination = tempDir.resolve("extracted$extension")

            val compressed = compress(source, archive)
            val extracted = decompress(archive, destination)

            val extractedFile = destination.resolve("linked.txt")
            assertEquals(ExecutionResult.success(), compressed, extension)
            assertEquals(ExecutionResult.success(), extracted, extension)
            assertFalse(Files.isSymbolicLink(extractedFile), extension)
            assertEquals("shared", extractedFile.readText(), extension)
        }
    }

    private fun zip(vararg entries: Pair<String, String>): Path {
        val archive = tempDir.resolve("input.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return archive
    }

    private fun files(root: Path): List<String> = Files.walk(root).use { paths ->
        paths.filter { Files.isRegularFile(it) }.map { it.relativeTo(root).toString() }.sorted().toList()
    }

    private fun compress(from: Path, to: Path, replace: Boolean = true): ExecutionResult {
        val parameters = parameters(from, to, replace)
        return CompressAction().execute(step("simplecloud/compress", parameters), parameters, context())
    }

    private fun decompress(from: Path, to: Path, replace: Boolean = true): ExecutionResult {
        val parameters = parameters(from, to, replace)
        return DecompressAction().execute(step("simplecloud/decompress", parameters), parameters, context())
    }

    private fun parameters(from: Path, to: Path, replace: Boolean) = BasicConfigurationNode.root().also {
        it.node("from").set(from.toString())
        it.node("to").set(to.toString())
        it.node("replace").set(replace)
    }

    private fun step(uses: String, parameters: BasicConfigurationNode) =
        WorkflowStepConfig(name = "archive", uses = uses, with = parameters)

    private companion object {
        const val LONG_NAME_LENGTH = 150
    }

    private fun context() = WorkflowContext(
        WorkflowExecutor(emptyList()),
        WorkflowConfig(name = "archive"),
        BasicConfigurationNode.root(),
    )
}
