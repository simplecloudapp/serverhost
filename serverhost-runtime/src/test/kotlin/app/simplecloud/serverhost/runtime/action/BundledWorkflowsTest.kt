package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.runtime.launcher.ResourceExtractor
import app.simplecloud.serverhost.workflows.Workflows
import app.simplecloud.serverhost.workflows.action.WorkflowAction
import app.simplecloud.serverhost.workflows.action.defaults.CopyAction
import app.simplecloud.serverhost.workflows.action.defaults.DeleteAction
import app.simplecloud.serverhost.workflows.action.defaults.ForEachAction
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.repository.WorkflowRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Runs the workflows the serverhost ships (`internal/setup` and `internal/cleanup`), so that a change to how steps run
 * can't break them. Plugin loading and configurators have their own tests; here they are no-ops.
 */
class BundledWorkflowsTest {

    private val root = Files.createTempDirectory("bundled-workflows")
    private val workflowsDirectory = root.resolve("workflows")
    private val serverDirectory = root.resolve("server")
    private val templatesDirectory = root.resolve("templates")
    private val scope = CoroutineScope(SupervisorJob())
    private val repository = WorkflowRepository(workflowsDirectory, scope)
    private val workflows = loadBundledWorkflows()

    @AfterTest
    fun stopWatchingAndDeleteTheFiles() {
        workflows.close()
        repository.close()
        scope.cancel()
        root.toFile().deleteRecursively()
    }

    @Test
    fun `setup copies the tagged templates and keeps the files the server directory already has`() {
        writeFile(templatesDirectory.resolve("_tagged/lobby/lobby.txt"), "lobby template")
        writeFile(templatesDirectory.resolve("_tagged/lobby/server.properties"), "from the template")
        writeFile(templatesDirectory.resolve("_tagged/events/plugins/events.txt"), "events template")
        writeFile(serverDirectory.resolve("server.properties"), "from the server")
        val runtimeConfig = runtimeConfig(persistent = false)
        runtimeConfig.node("tags").setList(String::class.java, listOf("lobby", "events"))

        val result = workflows.executeWorkflow("internal/setup", runtimeConfig)

        assertEquals(true, result?.result?.success, result?.result?.errorMessage)
        assertEquals("lobby template", serverDirectory.resolve("lobby.txt").readText())
        assertEquals("events template", serverDirectory.resolve("plugins/events.txt").readText())
        assertEquals("from the server", serverDirectory.resolve("server.properties").readText())
    }

    @Test
    fun `cleanup of a persistent server deletes exactly the plugins that were downloaded`() {
        val downloaded = writeFile(serverDirectory.resolve("plugins/downloaded.jar"), "downloaded")
        val otherDownloaded = writeFile(serverDirectory.resolve("plugins/other-downloaded.jar"), "downloaded")
        val ownPlugin = writeFile(serverDirectory.resolve("plugins/own.jar"), "the user's own")
        val runtimeConfig = runtimeConfig(persistent = true)
        val downloadedPaths = listOf(downloaded.toString(), otherDownloaded.toString())
        runtimeConfig.node("workflow-store", "plugins", "downloaded-paths").setList(String::class.java, downloadedPaths)

        val result = workflows.executeWorkflow("internal/cleanup", runtimeConfig)

        assertEquals(true, result?.result?.success, result?.result?.errorMessage)
        assertFalse(downloaded.exists())
        assertFalse(otherDownloaded.exists())
        assertTrue(ownPlugin.exists())
        assertTrue(serverDirectory.exists())
    }

    // A start that failed before the server ran leaves none of the folders the cleanup copies, and no process ID.
    @Test
    fun `cleanup after a failed start succeeds without the folders it copies`() {
        serverDirectory.createDirectories()
        val runtimeConfig = runtimeConfig(persistent = false)
        runtimeConfig.node("start-failed").set(true)

        val result = workflows.executeWorkflow("internal/cleanup", runtimeConfig)

        assertEquals(true, result?.result?.success, result?.result?.errorMessage)
        assertFalse(serverDirectory.exists())
        assertFalse(root.resolve("cache/groups/Lobby").exists())
    }

    private fun loadBundledWorkflows(): Workflows {
        ResourceExtractor.extractResourceDirectoryIfMissing("structure/workflows", workflowsDirectory)
        val actions = listOf(
            CopyAction(),
            DeleteAction(),
            ForEachAction(),
            SucceedingAction("simplecloud/load-plugins"),
            SucceedingAction("simplecloud/configurate"),
        )
        val workflows = Workflows(repository, actions)
        workflows.loadAndWatchWorkflows()
        return workflows
    }

    private fun runtimeConfig(persistent: Boolean): ConfigurationNode {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("name").set("Lobby")
        runtimeConfig.node("nice-id").set("Lobby-1")
        runtimeConfig.node("type").set("server")
        runtimeConfig.node("software").set("paper")
        runtimeConfig.node("mapped-software").set("paper")
        runtimeConfig.node("persistent").set(persistent)
        runtimeConfig.node("cache-dir").set(root.resolve("cache").toString())
        runtimeConfig.node("templates").set(templatesDirectory.toString())
        runtimeConfig.node("server-dir").set(serverDirectory.toString())
        return runtimeConfig
    }

    private fun writeFile(path: Path, content: String): Path {
        path.parent.createDirectories()
        path.writeText(content)
        return path
    }

    private class SucceedingAction(private val identifier: String) : WorkflowAction {
        override fun getIdentifier(): String = identifier

        override fun execute(
            stepConfig: WorkflowStepConfig,
            parameters: ConfigurationNode,
            context: WorkflowContext,
        ): ExecutionResult = ExecutionResult.success()
    }
}
