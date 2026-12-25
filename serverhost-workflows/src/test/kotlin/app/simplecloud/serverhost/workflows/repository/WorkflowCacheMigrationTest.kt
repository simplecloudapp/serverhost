package app.simplecloud.serverhost.workflows.repository

import app.simplecloud.serverhost.workflows.action.defaults.CopyAction
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorkflowCacheMigrationTest {

    @TempDir
    lateinit var directory: Path

    private val scope = CoroutineScope(Dispatchers.IO)
    private lateinit var repository: WorkflowRepository

    private val legacyWorkflow = """
        # Keep my custom workflow
        name: Custom cache workflow
        variables:
          template: "{{ runtime.templates }}/{{ runtime.name }}"
          custom: /shared/custom-cache
        steps:
          - name: archive-logs
            uses: simplecloud/copy
            with:
              from: "{{ runtime.server-dir }}/logs"
              to: "{{ runtime.templates }}/cache/logs/{{ runtime.name }}"
              replace: false
          - name: cache-libraries
            uses: simplecloud/copy
            with:
              from: "{{ runtime.server-dir }}/libraries"
              to: "{{ runtime.templates }}/cache/{{ runtime.name }}/libraries"
    """.trimIndent()

    @BeforeTest
    fun configure() {
        repository = WorkflowRepository(directory, scope)
    }

    @AfterTest
    fun cleanup() {
        repository.close()
        scope.cancel()
    }

    @Test
    fun `read-only internal workflows load and archive into the local cache`() {
        assumeTrue("posix" in FileSystems.getDefault().supportedFileAttributeViews())
        val internal = Files.createDirectories(directory.resolve("internal"))
        val files = listOf(internal.resolve("setup.yml"), internal.resolve("cleanup.yml"))
        for (file in files) {
            Files.writeString(file, legacyWorkflow)
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r--r--"))
        }
        Files.setPosixFilePermissions(internal, PosixFilePermissions.fromString("r-xr-xr-x"))

        try {
            repository.loadAndWatch()
            val cleanup = requireNotNull(repository.findById("internal/cleanup"))
            val setup = requireNotNull(repository.findById("internal/setup"))
            assertEquals(
                "{{ runtime.cache-dir }}/groups/{{ runtime.name }}/libraries",
                setup.steps[1].with.node("to").string,
            )
            assertEquals(false, cleanup.steps[0].with.node("replace").rawScalar())
            assertEquals("{{ runtime.templates }}/{{ runtime.name }}", cleanup.variables.node("template").string)
            assertEquals("/shared/custom-cache", cleanup.variables.node("custom").string)

            val running = directory.resolve("running")
            Files.createDirectories(running.resolve("logs"))
            Files.createDirectories(running.resolve("libraries"))
            Files.writeString(running.resolve("logs/latest.log"), "server log")
            Files.writeString(running.resolve("libraries/library.jar"), "library")
            val cache = directory.resolve("host-cache")
            val templates = directory.resolve("templates")
            val runtime = BasicConfigurationNode.root()
            runtime.node("name").set("lobby")
            runtime.node("server-dir").set(running.toString())
            runtime.node("cache-dir").set(cache.toString())
            runtime.node("templates").set(templates.toString())

            val result = WorkflowExecutor(
                listOf(CopyAction()),
            ).executeWorkflow(cleanup, runtime) {
            }

            assertTrue(result.result.success, result.result.errorMessage)
            assertEquals("server log", cache.resolve("logs/lobby/latest.log").readText())
            assertEquals("library", cache.resolve("groups/lobby/libraries/library.jar").readText())
            assertFalse(templates.exists())
            for (file in files) {
                assertEquals(legacyWorkflow, file.readText())
            }
        } finally {
            Files.setPosixFilePermissions(internal, PosixFilePermissions.fromString("rwx------"))
            for (file in files) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
            }
        }
    }

    @Test
    fun `reloading internal workflows reapplies migration and preserves edits`() {
        val file = directory.resolve("internal/cleanup.yml")
        Files.createDirectories(file.parent)
        Files.writeString(file, legacyWorkflow)
        repository.loadAndWatch()
        val updated = legacyWorkflow.replace("name: Custom cache workflow", "name: Updated workflow")
        Files.writeString(file, updated)

        repository.loadAndWatch()
        val reloaded = requireNotNull(repository.findById("internal/cleanup"))

        assertEquals("Updated workflow", reloaded.name)
        assertEquals("{{ runtime.cache-dir }}/logs/{{ runtime.name }}", reloaded.steps[0].with.node("to").string)
        assertEquals(updated, file.readText())
    }

    @Test
    fun `custom workflows keep their configured cache paths`() {
        for (path in listOf("custom.yml", "custom/setup.yml", "custom/internal/cleanup.yml")) {
            val file = directory.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, legacyWorkflow)
        }

        repository.loadAndWatch()
        val workflows = listOf("custom", "custom/setup", "custom/internal/cleanup").map { id ->
            requireNotNull(repository.findById(id))
        }

        for (workflow in workflows) {
            assertEquals(
                "{{ runtime.templates }}/cache/logs/{{ runtime.name }}",
                workflow.steps[0].with.node("to").string,
            )
            assertEquals(
                "{{ runtime.templates }}/cache/{{ runtime.name }}/libraries",
                workflow.steps[1].with.node("to").string,
            )
        }
    }
}
