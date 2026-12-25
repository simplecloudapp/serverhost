package app.simplecloud.serverhost.workflows.action.defaults

import app.simplecloud.serverhost.workflows.config.WorkflowConfig
import app.simplecloud.serverhost.workflows.config.WorkflowStepConfig
import app.simplecloud.serverhost.workflows.executor.WorkflowContext
import app.simplecloud.serverhost.workflows.executor.WorkflowExecutor
import app.simplecloud.serverhost.workflows.util.SecretCopyIndex
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CopyActionTest {

    @TempDir
    lateinit var tempDir: Path

    private val copyAction = CopyAction()
    private val workflowExecutor = WorkflowExecutor(emptyList())

    @Test
    fun `relative glob patterns exclude matching files`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")

        Files.createDirectories(sourceDir.resolve("plugins"))
        Files.writeString(sourceDir.resolve("plugins/keep.txt"), "keep")
        Files.writeString(sourceDir.resolve("plugins/skip.jar"), "skip")
        Files.writeString(sourceDir.resolve("server.properties"), "motd=test")

        val parameters = createParameters(
            from = sourceDir.toString(),
            to = targetDir.toString(),
            exclude = listOf("plugins/*.jar"),
        )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertTrue(targetDir.resolve("plugins/keep.txt").exists())
        assertFalse(targetDir.resolve("plugins/skip.jar").exists())
        assertEquals("motd=test", targetDir.resolve("server.properties").readText())
    }

    @Test
    fun `an exclude expression resolving to a workflow store list excludes every path in it`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        val downloadedPlugin = sourceDir.resolve("plugins/downloaded.jar")

        Files.createDirectories(sourceDir.resolve("plugins"))
        Files.writeString(downloadedPlugin, "downloaded")
        Files.writeString(sourceDir.resolve("plugins/keep.jar"), "keep")
        Files.writeString(sourceDir.resolve("plugins/config.yml"), "configured")

        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("workflow-store", "plugins", "downloaded-paths").set(listOf(downloadedPlugin.toString()))

        val parameters = createParameters(
            from = sourceDir.toString(),
            to = targetDir.toString(),
            excludeExpression = "{{ runtime.workflow-store.plugins.downloaded-paths }}",
        )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext(runtimeConfig))

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertFalse(targetDir.resolve("plugins/downloaded.jar").exists())
        assertTrue(targetDir.resolve("plugins/keep.jar").exists())
        assertEquals("configured", targetDir.resolve("plugins/config.yml").readText())
    }

    @Test
    fun `an absolute directory path excludes the directory with everything below it`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")

        Files.writeString(
            sourceDir.resolve("server.properties").also {
                Files.createDirectories(it.parent)
            },
            "motd=test",
        )
        Files.writeString(sourceDir.resolve("logs/latest.log").also { Files.createDirectories(it.parent) }, "skip logs")
        Files.writeString(
            sourceDir.resolve("plugins/keep.jar").also {
                Files.createDirectories(it.parent)
            },
            "skip plugins",
        )
        Files.writeString(
            sourceDir.resolve("config/paper.yml").also {
                Files.createDirectories(it.parent)
            },
            "keep config",
        )

        val parameters = createParameters(
            from = sourceDir.toString(),
            to = targetDir.toString(),
            exclude = listOf(
                sourceDir.resolve("logs").toString(),
                sourceDir.resolve("plugins").toString(),
            ),
        )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertTrue(targetDir.resolve("server.properties").exists())
        assertTrue(targetDir.resolve("config/paper.yml").exists())
        assertFalse(targetDir.resolve("logs").exists())
        assertFalse(targetDir.resolve("plugins").exists())
    }

    @Test
    fun `list entries with templates exclude the directories they name`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")

        Files.writeString(
            sourceDir.resolve("server.properties").also {
                Files.createDirectories(it.parent)
            },
            "motd=test",
        )
        Files.writeString(sourceDir.resolve("logs/latest.log").also { Files.createDirectories(it.parent) }, "skip logs")
        Files.writeString(
            sourceDir.resolve("plugins/keep.jar").also {
                Files.createDirectories(it.parent)
            },
            "skip plugins",
        )

        val runtimeConfig = BasicConfigurationNode.root()
        runtimeConfig.node("server-dir").set(sourceDir.toString())

        val parameters = createParameters(
            from = "{{ runtime.server-dir }}",
            to = targetDir.toString(),
            exclude = listOf(
                "{{ runtime.server-dir }}/logs",
                "{{ runtime.server-dir }}/plugins",
            ),
        )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext(runtimeConfig))

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertTrue(targetDir.resolve("server.properties").exists())
        assertFalse(targetDir.resolve("logs").exists(), "logs dir should be excluded")
        assertFalse(targetDir.resolve("plugins").exists(), "plugins dir should be excluded")
    }

    @Test
    fun `an absolute exclude rule skips a single source file`() {
        val sourceFile = tempDir.resolve("plugin.jar")
        val targetDir = tempDir.resolve("target")

        val parameters = createParameters(
            from = sourceFile.toString(),
            to = targetDir.toString(),
            exclude = listOf(sourceFile.toString()),
        )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)
        Files.writeString(sourceFile, "skip")

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertFalse(targetDir.resolve("plugin.jar").exists())
    }

    @Test
    fun `copy indexes secret placeholders while copying`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        Files.writeString(
            sourceDir.resolve("plugins/example/config.yml").also { Files.createDirectories(it.parent) },
            "token={{ secrets.API_TOKEN }}",
        )
        Files.writeString(sourceDir.resolve("server.properties"), "motd=No secrets here")
        val context = createContext()
        val parameters = createParameters(from = sourceDir.toString(), to = targetDir.toString())
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertTrue(SecretCopyIndex.read(context).active)
        assertEquals(
            listOf(targetDir.resolve("plugins/example/config.yml").toAbsolutePath().normalize().toString()),
            SecretCopyIndex.read(context).candidatePaths,
        )
        assertEquals("token={{ secrets.API_TOKEN }}", targetDir.resolve("plugins/example/config.yml").readText())
        assertEquals("motd=No secrets here", targetDir.resolve("server.properties").readText())
    }

    @Test
    fun `copy marks the index incomplete when placeholder indexing is disabled`() {
        val source = tempDir.resolve("source.yml")
        val target = tempDir.resolve("target.yml")
        Files.writeString(source, "token={{ secrets.API_TOKEN }}")
        val context = createContext().also {
            SecretCopyIndex.recordCopied(it, emptyList())
        }
        val parameters = createParameters(
            from = source.toString(),
            to = target.toString(),
            indexSecretPlaceholders = false,
        )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertTrue(SecretCopyIndex.read(context).incomplete)
    }

    @Test
    fun `copy skips the whole subtree of a directory matched by a relative glob`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        Files.createDirectories(sourceDir.resolve("a/b"))
        Files.createDirectories(sourceDir.resolve("logs/deep"))
        Files.writeString(sourceDir.resolve("a/b/c.txt"), "c")
        Files.writeString(sourceDir.resolve("logs/latest.log"), "log")
        Files.writeString(sourceDir.resolve("logs/deep/old.txt"), "old")
        Files.createDirectories(sourceDir.resolve("empty"))
        val parameters =
            createParameters(
                from = sourceDir.toString(),
                to = targetDir.toString(),
                exclude = listOf("log*"),
            )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals("c", targetDir.resolve("a/b/c.txt").readText())
        assertTrue(Files.isDirectory(targetDir.resolve("empty")))
        assertFalse(targetDir.resolve("logs").exists())
    }

    @Test
    fun `copy without replace keeps existing files in directories`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        Files.createDirectories(sourceDir.resolve("config"))
        Files.writeString(sourceDir.resolve("config/existing.yml"), "new")
        Files.writeString(sourceDir.resolve("config/fresh.yml"), "fresh")
        Files.createDirectories(targetDir.resolve("config"))
        Files.writeString(targetDir.resolve("config/existing.yml"), "old")
        val parameters = createParameters(from = sourceDir.toString(), to = targetDir.toString()).also {
            it.node("replace").set(false)
        }
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals("old", targetDir.resolve("config/existing.yml").readText())
        assertEquals("fresh", targetDir.resolve("config/fresh.yml").readText())
    }

    // The kept file isn't indexed even if it holds a placeholder, but the copy still looked at what it copied.
    @Test
    fun `a file kept without replace isn't indexed, and the index is active`() {
        val source = tempDir.resolve("source.yml")
        val target = tempDir.resolve("target.yml")
        Files.writeString(source, "token={{ secrets.API_TOKEN }}")
        Files.writeString(target, "token={{ secrets.OLD_TOKEN }}")
        val context = createContext()
        val parameters = createParameters(from = source.toString(), to = target.toString()).also {
            it.node("replace").set(false)
        }
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals("token={{ secrets.OLD_TOKEN }}", target.readText())
        assertTrue(SecretCopyIndex.read(context).active)
        assertEquals(emptyList(), SecretCopyIndex.read(context).candidatePaths)
    }

    @Test
    fun `copy with replace replaces an empty directory where a file would go and fails on a non-empty one`() {
        val sourceDir = tempDir.resolve("source")
        val emptyTarget = tempDir.resolve("empty-target")
        val fullTarget = tempDir.resolve("full-target")
        Files.createDirectories(sourceDir)
        Files.writeString(sourceDir.resolve("plugin.jar"), "new")
        // Long enough to be scanned for secret placeholders, which writes the copy through its own stream.
        Files.writeString(sourceDir.resolve("server.properties"), "motd=A new server")
        Files.createDirectories(emptyTarget.resolve("plugin.jar"))
        Files.createDirectories(emptyTarget.resolve("server.properties"))
        Files.createDirectories(fullTarget.resolve("plugin.jar"))
        Files.writeString(fullTarget.resolve("plugin.jar/kept.txt"), "kept")
        val intoEmpty = createParameters(from = sourceDir.toString(), to = emptyTarget.toString()).also {
            it.node("replace").set(true)
        }
        val intoFull = createParameters(from = sourceDir.toString(), to = fullTarget.toString()).also {
            it.node("replace").set(true)
        }

        val intoEmptyStep = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = intoEmpty)
        val intoFullStep = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = intoFull)

        val emptyResult = copyAction.execute(intoEmptyStep, intoEmpty, createContext())
        val fullResult = copyAction.execute(intoFullStep, intoFull, createContext())

        assertTrue(emptyResult.success, "Expected success but got: ${emptyResult.errorMessage}")
        assertEquals("new", emptyTarget.resolve("plugin.jar").readText())
        assertEquals("motd=A new server", emptyTarget.resolve("server.properties").readText())
        assertFalse(fullResult.success)
        assertEquals("kept", fullTarget.resolve("plugin.jar/kept.txt").readText())
    }

    @Test
    fun `copy without replace keeps an existing file where a directory would go`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        Files.createDirectories(sourceDir.resolve("config"))
        Files.writeString(sourceDir.resolve("config/settings.yml"), "new")
        Files.writeString(sourceDir.resolve("server.properties"), "motd=test")
        Files.createDirectories(targetDir)
        Files.writeString(targetDir.resolve("config"), "a file")
        val parameters = createParameters(from = sourceDir.toString(), to = targetDir.toString()).also {
            it.node("replace").set(false)
        }
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals("a file", targetDir.resolve("config").readText())
        assertEquals("motd=test", targetDir.resolve("server.properties").readText())
    }

    @Test
    fun `copy of a directory without replace keeps an existing file at the destination`() {
        val sourceDir = tempDir.resolve("source")
        val target = tempDir.resolve("target")
        Files.createDirectories(sourceDir)
        Files.writeString(sourceDir.resolve("server.properties"), "motd=test")
        Files.writeString(target, "a file")
        val parameters = createParameters(from = sourceDir.toString(), to = target.toString()).also {
            it.node("replace").set(false)
        }
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals("a file", target.readText())
    }

    @Test
    fun `copy without replace keeps an existing directory where a file would go`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        Files.createDirectories(sourceDir)
        Files.writeString(sourceDir.resolve("plugins"), "a file")
        Files.createDirectories(targetDir.resolve("plugins"))
        val parameters = createParameters(from = sourceDir.toString(), to = targetDir.toString()).also {
            it.node("replace").set(false)
        }
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertTrue(Files.isDirectory(targetDir.resolve("plugins")))
        assertFalse(targetDir.resolve("plugins/plugins").exists())
    }

    @Test
    fun `copy of a single file without replace keeps an existing file where a parent directory would go`() {
        val sourceFile = tempDir.resolve("server.properties")
        Files.writeString(sourceFile, "motd=test")
        val fileInTheWay = tempDir.resolve("target")
        Files.writeString(fileInTheWay, "a file")
        val target = fileInTheWay.resolve("config/server.properties")
        val parameters = createParameters(from = sourceFile.toString(), to = target.toString()).also {
            it.node("replace").set(false)
        }
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals("a file", fileInTheWay.readText())
    }

    @Test
    fun `copy merges indexed placeholder paths sorted with earlier ones`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        Files.createDirectories(sourceDir.resolve("z/deep"))
        Files.writeString(sourceDir.resolve("z/deep/b.yml"), "a={{ env.B }}")
        Files.writeString(sourceDir.resolve("a.yml"), "a={{ secrets.A }}")
        val context = createContext().also {
            SecretCopyIndex.recordCopied(it, listOf(Path.of("/earlier/file.yml")))
        }
        val parameters = createParameters(from = sourceDir.toString(), to = targetDir.toString())
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        val normalizedTarget = targetDir.toAbsolutePath().normalize()
        assertEquals(
            listOf(
                "/earlier/file.yml",
                normalizedTarget.resolve("a.yml").toString(),
                normalizedTarget.resolve("z/deep/b.yml").toString(),
            ).sorted(),
            SecretCopyIndex.read(context).candidatePaths,
        )
    }

    @Test
    fun `copy of a single file into an existing directory keeps the file name`() {
        val source = tempDir.resolve("server.properties")
        val targetDir = tempDir.resolve("target")
        Files.writeString(source, "motd={{ secrets.MOTD }}")
        Files.createDirectories(targetDir)
        val context = createContext()
        val parameters = createParameters(from = source.toString(), to = targetDir.toString())
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertEquals("motd={{ secrets.MOTD }}", targetDir.resolve("server.properties").readText())
        assertEquals(
            listOf(targetDir.resolve("server.properties").toAbsolutePath().normalize().toString()),
            SecretCopyIndex.read(context).candidatePaths,
        )
    }

    @Test
    fun `copy of a missing source succeeds without creating anything`() {
        val targetDir = tempDir.resolve("target")
        val parameters = createParameters(from = tempDir.resolve("missing").toString(), to = targetDir.toString())
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)
        val context = createContext()

        val result = copyAction.execute(stepConfig, parameters, context)

        assertTrue(result.success)
        assertFalse(targetDir.exists())
        assertFalse(SecretCopyIndex.read(context).active)
    }

    @Test
    fun `copy creates a missing source directory when asked to`() {
        val sourceDir = tempDir.resolve("missing")
        val targetDir = tempDir.resolve("target")
        val parameters = createParameters(from = sourceDir.toString(), to = targetDir.toString()).also {
            it.node("init-dir-if-missing").set(true)
        }
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

        val result = copyAction.execute(stepConfig, parameters, createContext())

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertTrue(Files.isDirectory(sourceDir))
        assertTrue(Files.isDirectory(targetDir))
    }

    /**
     * Files.copy copies the target of a link, so a symbolic link to a directory becomes an empty directory and isn't
     * followed, whether or not placeholders are indexed.
     */
    @Test
    fun `copy does not follow symlinked directories`() {
        createSymlinkedDirectory(tempDir.resolve("source/link"))

        listOf(true, false).forEach { indexSecretPlaceholders ->
            val targetDir = tempDir.resolve("target-$indexSecretPlaceholders")
            val parameters = createParameters(
                from = tempDir.resolve("source").toString(),
                to = targetDir.toString(),
                indexSecretPlaceholders = indexSecretPlaceholders,
            )
            val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)
            val context = createContext()

            val result = copyAction.execute(stepConfig, parameters, context)

            assertTrue(result.success, "index-secret-placeholders=$indexSecretPlaceholders: ${result.errorMessage}")
            assertTrue(Files.isDirectory(targetDir.resolve("link")))
            assertFalse(targetDir.resolve("link/inner.txt").exists())
            assertEquals(emptyList(), SecretCopyIndex.read(context).candidatePaths)
        }
    }

    @Test
    fun `copy indexes the content of a symlinked file`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        Files.createDirectories(sourceDir)
        val linkedFile = Files.writeString(tempDir.resolve("linked.yml"), "token: {{ secrets.TOKEN }}")
        val linkCreated = runCatching {
            Files.createSymbolicLink(sourceDir.resolve("config.yml"), linkedFile)
        }.isSuccess
        assumeTrue(linkCreated)
        val parameters = createParameters(from = sourceDir.toString(), to = targetDir.toString())
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)
        val context = createContext()

        val result = copyAction.execute(stepConfig, parameters, context)

        assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
        assertFalse(Files.isSymbolicLink(targetDir.resolve("config.yml")))
        assertEquals("token: {{ secrets.TOKEN }}", targetDir.resolve("config.yml").readText())
        assertEquals(
            listOf(targetDir.resolve("config.yml").toAbsolutePath().normalize().toString()),
            SecretCopyIndex.read(context).candidatePaths,
        )
    }

    /**
     * A broken symbolic link fails the whole copy, with or without placeholder indexing: Files.copy copies the target
     * of a link, and there is none.
     */
    @Test
    fun `copy fails on a broken symlink`() {
        val sourceDir = tempDir.resolve("source")
        Files.createDirectories(sourceDir)
        val linkCreated = runCatching {
            Files.createSymbolicLink(sourceDir.resolve("link"), tempDir.resolve("missing"))
        }.isSuccess
        assumeTrue(linkCreated)

        val errors = listOf(true, false).map { indexSecretPlaceholders ->
            val parameters = createParameters(
                from = sourceDir.toString(),
                to = tempDir.resolve("target-$indexSecretPlaceholders").toString(),
                indexSecretPlaceholders = indexSecretPlaceholders,
            )
            val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)

            val result = copyAction.execute(stepConfig, parameters, createContext())

            assertFalse(result.success, "index-secret-placeholders=$indexSecretPlaceholders")
            result.errorMessage
        }
        assertEquals(listOf("Error during copy operation: ${sourceDir.resolve("link")}"), errors.distinct())
    }

    @Test
    fun `copy skips an excluded directory it cannot read`() {
        val sourceDir = tempDir.resolve("source")
        val targetDir = tempDir.resolve("target")
        val lockedDir = sourceDir.resolve("locked")
        Files.createDirectories(lockedDir)
        Files.writeString(lockedDir.resolve("secret.txt"), "secret")
        Files.writeString(sourceDir.resolve("server.properties"), "motd=test")
        val parameters = createParameters(
            from = sourceDir.toString(),
            to = targetDir.toString(),
            exclude = listOf(lockedDir.toString()),
        )
        val stepConfig = WorkflowStepConfig(name = "copy-test", uses = "simplecloud/copy", with = parameters)
        val permissions = runCatching { Files.getPosixFilePermissions(lockedDir) }.getOrNull()
        assumeTrue(permissions != null)
        Files.setPosixFilePermissions(lockedDir, emptySet())
        try {
            assumeTrue(!Files.isReadable(lockedDir), "the directory stays readable, e.g. for root")

            val result = copyAction.execute(stepConfig, parameters, createContext())

            assertTrue(result.success, "Expected success but got: ${result.errorMessage}")
            assertEquals("motd=test", targetDir.resolve("server.properties").readText())
            assertFalse(targetDir.resolve("locked").exists())
        } finally {
            Files.setPosixFilePermissions(lockedDir, permissions)
        }
    }

    /**
     * Creates [link] pointing to a directory with a file `inner.txt`, or skips the test if links can't be created.
     */
    private fun createSymlinkedDirectory(link: Path) {
        val linkedDir = tempDir.resolve("linked")
        Files.createDirectories(link.parent)
        Files.createDirectories(linkedDir)
        Files.writeString(linkedDir.resolve("inner.txt"), "inner")
        val linkCreated = runCatching { Files.createSymbolicLink(link, linkedDir) }.isSuccess
        assumeTrue(linkCreated)
    }

    private fun createContext(runtimeConfig: ConfigurationNode = BasicConfigurationNode.root()): WorkflowContext {
        return WorkflowContext(workflowExecutor, WorkflowConfig(name = "copy-test"), runtimeConfig)
    }

    private fun createParameters(
        from: String,
        to: String,
        exclude: List<String> = emptyList(),
        excludeExpression: String? = null,
        indexSecretPlaceholders: Boolean = true,
    ): ConfigurationNode {
        val parameters = BasicConfigurationNode.root()
        parameters.node("from").set(from)
        parameters.node("to").set(to)
        parameters.node("index-secret-placeholders").set(indexSecretPlaceholders)

        when {
            exclude.isNotEmpty() -> exclude.forEach { parameters.node("exclude").appendListNode().set(it) }
            excludeExpression != null -> parameters.node("exclude").set(excludeExpression)
        }

        return parameters
    }
}
