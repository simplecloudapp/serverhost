package app.simplecloud.serverhost.runtime.action

import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.runtime.secrets.Sha256
import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretBindings
import app.simplecloud.serverhost.runtime.secrets.files.PendingSecretValueBinding
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.secrets.files.SecretValueBinding
import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.ExecutionResult
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.util.SecretCopyIndex
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ApplySecretsActionTest {

    @TempDir
    lateinit var serverDirectory: Path

    @Test
    fun `uses the copy index instead of scanning unrelated files`() {
        writeServerFile("config.yml", "token={{ secrets.API_TOKEN }}\n")
        writeServerFile("untracked.yml", "token={{ secrets.UNTRACKED_TOKEN }}\n")
        val secrets = BasicConfigurationNode.root().also { it.node("API_TOKEN").set("context-token") }
        val context = workflowContext(secrets) {
            SecretCopyIndex.recordCopied(it, listOf(serverDirectory.resolve("config.yml")))
        }

        val result = execute(context)

        assertTrue(result.success, result.errorMessage)
        assertEquals("token=context-token\n", serverDirectory.resolve("config.yml").readText())
        assertEquals(
            "token={{ secrets.UNTRACKED_TOKEN }}\n",
            serverDirectory.resolve("untracked.yml").readText(),
        )
        val clearedIndex = SecretCopyIndex.Recorded(active = false, incomplete = false, candidatePaths = emptyList())
        assertEquals(clearedIndex, SecretCopyIndex.read(context))
    }

    @Test
    fun `discovers files when a copy skipped indexing`() {
        writeServerFile("config.yml", "token={{ secrets.API_TOKEN }}\n")
        writeEmptyManifest()
        val secrets = BasicConfigurationNode.root().also { it.node("API_TOKEN").set("context-token") }
        val context = workflowContext(secrets) {
            SecretCopyIndex.recordCopied(it, emptyList())
            SecretCopyIndex.markIncomplete(it)
        }

        val result = execute(context)

        assertTrue(result.success, result.errorMessage)
        assertEquals("token=context-token\n", serverDirectory.resolve("config.yml").readText())
        val clearedIndex = SecretCopyIndex.Recorded(active = false, incomplete = false, candidatePaths = emptyList())
        assertEquals(clearedIndex, SecretCopyIndex.read(context))
    }

    @Test
    fun `retains configurator bindings until secret application succeeds`() {
        val file = serverDirectory.resolve("forwarding.secret")
        file.writeText("{{ secrets.VELOCITY_SECRET }}")
        val secretsNode = BasicConfigurationNode.root()
        val context = workflowContext(secretsNode) {
            SecretCopyIndex.recordCopied(it, listOf(file))
        }
        PendingSecretBindings.add(
            context,
            listOf(
                PendingSecretValueBinding(
                    file = file,
                    binding = SecretValueBinding(
                        type = ConfiguratorType.TXT,
                        configurationPath = emptyList(),
                        templateValue = "{{ secrets.VELOCITY_SECRET }}",
                        materializedValueSha256 = Sha256.hex("velocity-secret"),
                        secretKeys = listOf("VELOCITY_SECRET"),
                    ),
                ),
            ),
        )

        val action = ApplySecretsAction(SecretFileAccessCoordinator())
        val failed = execute(context, action)

        assertFalse(failed.success)
        assertEquals(1, PendingSecretBindings.load(context).size)
        assertEquals("{{ secrets.VELOCITY_SECRET }}", file.readText())

        secretsNode.node("VELOCITY_SECRET").set("velocity-secret")
        val retried = execute(context, action)

        assertTrue(retried.success, retried.errorMessage)
        assertEquals("velocity-secret", file.readText())
        assertTrue(PendingSecretBindings.load(context).isEmpty())
    }

    private fun workflowContext(
        secretsNode: ConfigurationNode,
        configure: (WorkflowContext) -> Unit,
    ): WorkflowContext {
        val runtimeConfig = BasicConfigurationNode.root().also {
            it.node("server-dir").set(serverDirectory.toString())
            it.node("persistent").set(false)
        }
        val initializer: (WorkflowContext) -> Unit = {
            it.setContextSection("secrets", secretsNode)
            configure(it)
        }
        return WorkflowContext(
            WorkflowExecutor(emptyList()),
            WorkflowConfig(name = "apply-secrets-test"),
            runtimeConfig,
        ).also(initializer)
    }

    private fun execute(
        context: WorkflowContext,
        action: ApplySecretsAction = ApplySecretsAction(SecretFileAccessCoordinator()),
    ): ExecutionResult {
        val parameters = BasicConfigurationNode.root().also {
            it.node("dir").set("{{ runtime.server-dir }}")
        }
        val step = WorkflowStepConfig(
            name = "apply-secrets",
            uses = ApplySecretsAction.IDENTIFIER,
            with = parameters,
        )
        return action.execute(step, parameters, context)
    }

    private fun writeServerFile(relativePath: String, content: String) {
        serverDirectory.resolve(relativePath).also { it.parent.createDirectories() }.writeText(content)
    }

    private fun writeEmptyManifest() {
        serverDirectory.resolve(".simplecloud/secrets").createDirectories()
            .resolve("manifest.yml")
            .writeText("version: 1\nfiles: []\n")
    }
}
