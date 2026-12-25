package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.test.testWorkflows
import app.simplecloud.serverhost.workflows.ContextSectionSource
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApplySecretsWorkflowTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `applies secrets through the automatic post-workflow step`() {
        val file = tempDir.resolve("server.properties")
        file.writeText("password={{ secrets.password }}\n")
        val secrets = BasicConfigurationNode.root()
        secrets.node("password").set("database-password")
        val workflows = testWorkflows(
            actions = listOf(ApplySecretsAction(SecretFileAccessCoordinator())),
            contextSections = mapOf("secrets" to ContextSectionSource { secrets }),
        )
        val runtimeConfig = BasicConfigurationNode.root().also { runtime ->
            runtime.node("server-dir").set(tempDir.toString())
            runtime.node("persistent").set(false)
        }

        val result = ApplySecretsWorkflow.execute(workflows, runtimeConfig)

        assertTrue(result.result.success, result.result.errorMessage)
        assertEquals("password=database-password\n", file.readText())
        assertTrue(tempDir.resolve(".simplecloud/secrets/manifest.yml").isRegularFile())
    }
}
