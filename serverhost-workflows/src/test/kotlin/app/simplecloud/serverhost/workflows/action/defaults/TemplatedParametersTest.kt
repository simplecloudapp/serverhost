package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Checks that templates work in the boolean and duration parameters of steps, at the top level of a workflow and nested
 * in `simplecloud/foreach`, as users write them in workflow files.
 */
class TemplatedParametersTest {

    @TempDir
    lateinit var tempDir: Path

    private val executor = WorkflowExecutor(listOf(CopyAction(), DeleteAction(), ForEachAction()))

    @Test
    fun `a top-level step translates a templated replace and min-age`() {
        val workflow = readWorkflow(
            """
            name: templated
            variables:
              replace: "false"
              min-age: 1d
            steps:
              - name: copy
                uses: simplecloud/copy
                with:
                  from: "{{ runtime.dir }}/source"
                  to: "{{ runtime.dir }}/server"
                  replace: "{{ vars.replace }}"
              - name: delete
                uses: simplecloud/delete
                with:
                  path: "{{ runtime.dir }}/server-logs"
                  min-age: "{{ vars.min-age }}"
            """.trimIndent(),
        )
        writeSource()
        val server = writeServer("server")

        val result = executor.executeWorkflow(workflow, runtimeConfig()).result

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertServerFilesKept(server)
    }

    @Test
    fun `a nested step translates a templated replace and min-age`() {
        val workflow = readWorkflow(
            """
            name: templated
            variables:
              replace: "false"
              min-age: 1d
            steps:
              - name: each server
                uses: simplecloud/foreach
                with:
                  items: "{{ runtime.servers }}"
                  as: server
                  steps:
                    - name: copy
                      uses: simplecloud/copy
                      with:
                        from: "{{ runtime.dir }}/source"
                        to: "{{ runtime.dir }}/{{ vars.server }}"
                        replace: "{{ vars.replace }}"
                    - name: delete
                      uses: simplecloud/delete
                      with:
                        path: "{{ runtime.dir }}/{{ vars.server }}-logs"
                        min-age: "{{ vars.min-age }}"
            """.trimIndent(),
        )
        writeSource()
        val lobby = writeServer("lobby")
        val proxy = writeServer("proxy")

        val result = executor.executeWorkflow(workflow, runtimeConfig()).result

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertServerFilesKept(lobby)
        assertServerFilesKept(proxy)
    }

    private fun readWorkflow(yaml: String): WorkflowConfig {
        val node = YamlConfigurationLoader.builder().buildAndLoadString(yaml)
        return requireNotNull(node.get(WorkflowConfig::class.java))
    }

    private fun runtimeConfig(): BasicConfigurationNode {
        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("dir").set(tempDir.toString())
        runtimeConfig.node("servers").setList(String::class.java, listOf("lobby", "proxy"))
        return runtimeConfig
    }

    private fun writeSource() {
        val source = Files.createDirectories(tempDir.resolve("source"))
        Files.writeString(source.resolve("config.yml"), "new")
    }

    // A server directory with an existing config and a logs directory with an old and a fresh log.
    private fun writeServer(name: String): ServerFiles {
        val directory = Files.createDirectories(tempDir.resolve(name))
        val config = Files.writeString(directory.resolve("config.yml"), "old")
        val logs = Files.createDirectories(tempDir.resolve("$name-logs"))
        val oldLog = Files.writeString(logs.resolve("old.log"), "old")
        val freshLog = Files.writeString(logs.resolve("fresh.log"), "fresh")
        val twoDaysAgo = FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS))
        Files.setLastModifiedTime(oldLog, twoDaysAgo)
        return ServerFiles(config, oldLog, freshLog)
    }

    // replace false kept the existing config; min-age 1d deleted only the old log.
    private fun assertServerFilesKept(server: ServerFiles) {
        assertEquals("old", server.config.readText())
        assertFalse(server.oldLog.exists())
        assertTrue(server.freshLog.exists())
    }

    /** The files of one server directory that the workflow may change. */
    private data class ServerFiles(val config: Path, val oldLog: Path, val freshLog: Path)
}
