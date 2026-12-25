package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.exists
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DeleteActionTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `deletes a file`() {
        val file = Files.writeString(tempDir.resolve("file.txt"), "data")

        val result = delete(file.toString())

        assertEquals(ExecutionResult.success(), result)
        assertFalse(file.exists())
    }

    @Test
    fun `deletes a directory tree by default`() {
        val directory = tempDir.resolve("dir")
        Files.createDirectories(directory.resolve("nested"))
        Files.writeString(directory.resolve("nested/file.txt"), "data")

        val result = delete(directory.toString())

        assertEquals(ExecutionResult.success(), result)
        assertFalse(directory.exists())
    }

    @Test
    fun `refuses to delete a non-empty directory without force`() {
        val directory = tempDir.resolve("dir")
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("file.txt"), "data")

        val result = delete(directory.toString()) { it.node("force").set(false) }

        assertEquals(
            ExecutionResult.failure(
                "Error during delete operation: Cannot delete non-empty directory: $directory. " +
                    "Use force=true to delete non-empty directories.",
            ),
            result,
        )
        assertTrue(directory.exists())
    }

    @Test
    fun `keeps files younger than the minimum age`() {
        val directory = tempDir.resolve("logs")
        Files.createDirectories(directory)
        val old = Files.writeString(directory.resolve("old.log"), "old")
        val fresh = Files.writeString(directory.resolve("fresh.log"), "fresh")
        Files.setLastModifiedTime(old, FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS)))

        val result = delete(directory.toString()) { it.node("min-age").set("1d") }

        assertEquals(ExecutionResult.success(), result)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertTrue(directory.exists())
    }

    @Test
    fun `with a minimum age an old directory that holds a younger file is kept`() {
        val root = tempDir.resolve("logs")
        val directory = root.resolve("server")
        Files.createDirectories(directory)
        val fresh = Files.writeString(directory.resolve("latest.log"), "fresh")
        val twoDaysAgo = FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS))
        Files.setLastModifiedTime(directory, twoDaysAgo)
        Files.setLastModifiedTime(root, twoDaysAgo)

        val result = delete(root.toString()) { it.node("min-age").set("1d") }

        assertEquals(ExecutionResult.success(), result)
        assertTrue(fresh.exists())
    }

    @Test
    fun `without force a directory that is not empty fails also with a minimum age`() {
        val directory = tempDir.resolve("dir")
        Files.createDirectories(directory)
        Files.writeString(directory.resolve("file.txt"), "data")
        Files.setLastModifiedTime(directory, FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS)))

        val result = delete(directory.toString()) {
            it.node("force").set(false)
            it.node("min-age").set("1d")
        }

        assertEquals(false, result.success)
        assertTrue(directory.exists())
    }

    @Test
    fun `without force an error other than a non-empty directory keeps its own message`() {
        val parent = tempDir.resolve("locked")
        val directory = parent.resolve("dir")
        Files.createDirectories(directory)
        Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("r-xr-xr-x"))

        try {
            val result = delete(directory.toString()) { it.node("force").set(false) }

            assertEquals(false, result.success)
            assertFalse("non-empty" in result.errorMessage.orEmpty(), result.errorMessage)
        } finally {
            Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"))
        }
    }

    @Test
    fun `accepts every duration unit`() {
        for (minAge in listOf("10s", "10m", "10h", "10d")) {
            val file = Files.writeString(tempDir.resolve("file-$minAge.txt"), "data")
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(20, ChronoUnit.DAYS)))

            val result = delete(file.toString()) { it.node("min-age").set(minAge) }

            assertEquals(ExecutionResult.success(), result, minAge)
            assertFalse(file.exists(), minAge)
        }
    }

    @Test
    fun `fails on an invalid minimum age`() {
        val file = Files.writeString(tempDir.resolve("file.txt"), "data")

        val result = delete(file.toString()) { it.node("min-age").set("soon") }

        assertEquals(
            ExecutionResult.failure("Error during delete operation: Invalid duration format: soon"),
            result,
        )
        assertTrue(file.exists())
    }

    @Test
    fun `a missing path is not an error`() {
        val result = delete(tempDir.resolve("missing").toString())

        assertEquals(ExecutionResult.success(), result)
    }

    @Test
    fun `fails without a path`() {
        val parameters = BasicConfigurationNode.root()

        val result = DeleteAction().execute(step(parameters), parameters, context())

        assertEquals(ExecutionResult.failure("Missing required parameter: path"), result)
    }

    @Test
    fun `translates the path`() {
        val file = Files.writeString(tempDir.resolve("file.txt"), "data")
        val runtime = BasicConfigurationNode.root().also { it.node("dir").set(tempDir.toString()) }
        val parameters = BasicConfigurationNode.root().also { it.node("path").set("{{ runtime.dir }}/file.txt") }

        val result = DeleteAction().execute(step(parameters), parameters, context(runtime))

        assertEquals(ExecutionResult.success(), result)
        assertFalse(file.exists())
    }

    private fun delete(path: String, configure: (ConfigurationNode) -> Unit = {}): ExecutionResult {
        val parameters = BasicConfigurationNode.root().also {
            it.node("path").set(path)
            configure(it)
        }
        return DeleteAction().execute(step(parameters), parameters, context())
    }

    private fun step(parameters: ConfigurationNode) =
        WorkflowStepConfig(name = "delete", uses = "simplecloud/delete", with = parameters)

    private fun context(runtime: ConfigurationNode = BasicConfigurationNode.root()) =
        WorkflowContext(
            WorkflowExecutor(emptyList()),
            WorkflowConfig(name = "delete"),
            runtime,
        )
}
