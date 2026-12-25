package app.simplecloud.serverhost.runtime.server.deployment

import app.simplecloud.serverhost.runtime.minecraft.ServerVersionLoader
import app.simplecloud.serverhost.runtime.server.toConfigurationNode
import app.simplecloud.serverhost.runtime.test.testDownloader
import app.simplecloud.serverhost.runtime.test.testWorkflows
import app.simplecloud.serverhost.workflows.action.defaults.CopyAction
import app.simplecloud.serverhost.workflows.action.defaults.DeleteAction
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import build.buf.gen.simplecloud.controller.v2.StartServerRequest
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WorkflowCacheTest {

    @TempDir
    lateinit var directory: Path

    private val cachePath: Path
        get() = directory.resolve("host-cache")
    private val workflows = testWorkflows(listOf(CopyAction(), DeleteAction()))

    @Test
    fun `cleanup archives locally and setup restores reusable files without logs`() {
        val runtime = runtimeConfig()
        val serverDirectory = directory.resolve("running")
        val reusableFiles = listOf("plugins/.paper-remapped/plugin.jar", "libraries/library.jar", "versions/server.jar")
        for (path in reusableFiles + "logs/latest.log") {
            write(serverDirectory.resolve(path), path)
        }
        val legacyLog = directory.resolve("templates/cache/logs/old.log")
        write(legacyLog, "old log")

        val result = workflows.executeWorkflow(workflow("cleanup"), runtime)

        assertTrue(result.result.success, result.result.errorMessage)
        assertFalse(serverDirectory.exists())
        assertEquals("logs/latest.log", cachePath.resolve("logs/plugins/plugins-1-process/latest.log").readText())
        for (path in reusableFiles) {
            assertEquals(path, cachePath.resolve("groups/plugins/$path").readText())
        }
        assertEquals("old log", legacyLog.readText())
        Files.walk(directory.resolve("templates")).use { paths ->
            assertEquals(listOf(legacyLog), paths.filter { Files.isRegularFile(it) }.toList())
        }

        val setup = workflow("setup")
        val restore = setup.copy(steps = setup.steps.filter { it.name == "copy-from-cache" })
        val restored = workflows.executeWorkflow(restore, runtime)

        assertTrue(restored.result.success, restored.result.errorMessage)
        for (path in reusableFiles) {
            assertEquals(path, serverDirectory.resolve(path).readText())
        }
        assertFalse(serverDirectory.resolve("logs").exists())
    }

    @Test
    fun `disabling reusable cache still archives logs`() {
        val runtime = runtimeConfig()
        runtime.node("properties", "backup-into-cache").set(false)
        write(directory.resolve("running/logs/latest.log"), "log")
        write(directory.resolve("running/libraries/library.jar"), "library")

        val result = workflows.executeWorkflow(workflow("cleanup"), runtime)

        assertTrue(result.result.success, result.result.errorMessage)
        assertTrue(cachePath.resolve("logs/plugins/plugins-1-process/latest.log").exists())
        assertFalse(cachePath.resolve("groups").exists())
    }

    @Test
    fun `new and restored runtime configurations use the configured cache directory`() {
        val runtime = runtimeConfig()
        assertEquals(cachePath.toString(), runtime.node("cache-dir").string)

        runtime.node("cache-dir").set("cache")
        DeploymentInformationCache(cachePath).save("server-id", runtime)

        val restored = DeploymentInformationCache(cachePath).get("server-id")
        assertEquals(cachePath.toString(), restored.node("cache-dir").string)
        assertEquals("plugins", restored.node("name").string)
        assertTrue(cachePath.resolve("deployment/server-id.yml").exists())
    }

    @Test
    fun `deployment operations keep separate cache roots independent`() {
        val otherCachePath = directory.resolve("other-cache")
        val first = runtimeConfig()
        first.node("name").set("first")
        val second = runtimeConfig()
        second.node("name").set("second")

        DeploymentInformationCache(cachePath).save("server-id", first)
        DeploymentInformationCache(otherCachePath).save("server-id", second)

        assertEquals("first", DeploymentInformationCache(cachePath).get("server-id").node("name").string)
        val restored = DeploymentInformationCache(otherCachePath).loadAll().getValue("server-id")
        assertEquals("second", restored.node("name").string)
        assertEquals(otherCachePath.toString(), restored.node("cache-dir").string)

        DeploymentInformationCache(cachePath).delete("server-id")

        assertTrue(DeploymentInformationCache(cachePath).loadAll().isEmpty())
        assertEquals("second", DeploymentInformationCache(otherCachePath).get("server-id").node("name").string)
    }

    @Test
    fun `relative server artifacts use the configured cache directory`() {
        val jar = cachePath.resolve("servers/server.jar")
        write(jar, "server jar")

        val resolved = ServerVersionLoader(testDownloader()).findOrDownloadServerJar(cachePath, "server.jar")

        assertEquals(jar.toFile(), resolved)
    }

    private fun runtimeConfig(): ConfigurationNode {
        val runtime = StartServerRequest.getDefaultInstance().toConfigurationNode(cachePath)
        runtime.node("name").set("plugins")
        runtime.node("nice-id").set("plugins-1")
        runtime.node("process-id").set("process")
        runtime.node("templates").set(directory.resolve("templates").toString())
        runtime.node("server-dir").set(directory.resolve("running").toString())
        return runtime
    }

    private fun workflow(name: String): WorkflowConfig {
        val resource = requireNotNull(javaClass.getResource("/structure/workflows/internal/$name.yml"))
        val node = YamlConfigurationLoader.builder().buildAndLoadString(resource.readText())
        return requireNotNull(node.get(WorkflowConfig::class.java))
    }

    private fun write(file: Path, content: String) {
        Files.createDirectories(file.parent)
        Files.writeString(file, content)
    }
}
