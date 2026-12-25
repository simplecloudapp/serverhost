package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.runtime.secrets.Sha256
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretFileMaterializerTest {

    @TempDir
    lateinit var tempDir: Path

    private val materializer = SecretFileMaterializer(SecretFileAccessCoordinator())

    @Test
    fun `discovers, applies, and records secret placeholders automatically`() {
        writeServerFile(
            "server.properties",
            "password={{ secrets.DATABASE_PASSWORD }}\nport={{ runtime.port }}\n",
        )
        writeServerFile(
            "plugins/example/config.yml",
            "token: '{{secrets.API_TOKEN}}'\nrepeated: '{{ secrets.API_TOKEN }}'\n",
        )
        writeServerFile("unmanaged.yml", "No secret placeholders")

        val result = materializer.materialize(
            tempDir,
            mapOf(
                "DATABASE_PASSWORD" to "correct horse battery staple",
                "API_TOKEN" to "token-value",
            ),
        )

        assertTrue(result.serverDirectoryFound)
        assertEquals(2, result.managedFiles)
        assertEquals(2, result.filesDiscovered)
        assertEquals(2, result.filesWritten)
        assertEquals(3, result.substitutions)
        assertEquals(
            "password=correct horse battery staple\nport={{ runtime.port }}\n",
            tempDir.resolve("server.properties").readText(),
        )
        assertEquals(
            "token: 'token-value'\nrepeated: 'token-value'\n",
            tempDir.resolve("plugins/example/config.yml").readText(),
        )
        assertTrue(manifestPath().exists())
        val manifest = manifestPath().readText()
        assertTrue(manifest.contains("server.properties"))
        assertTrue(manifest.contains("plugins/example/config.yml"))
        assertTrue(manifest.contains("occurrences-semantically-bound: true"))
        assertFalse(manifest.contains("unmanaged.yml"))
        assertFalse(manifest.contains("correct horse battery staple"))
        assertFalse(manifest.contains("token-value"))
    }

    @Test
    fun `uses copy candidates without scanning unrelated files`() {
        writeServerFile("copied.yml", "token={{ secrets.COPIED_TOKEN }}\n")
        writeServerFile("not-copied.yml", "token={{ secrets.UNRELATED_TOKEN }}\n")

        val result = materializer.materialize(
            serverDirectory = tempDir,
            secrets = mapOf("COPIED_TOKEN" to "copied-value"),
            copiedCandidates = listOf(tempDir.resolve("copied.yml")),
            placeholderScan = PlaceholderScan.WHEN_MANIFEST_ASKS,
        )

        assertEquals(1, result.managedFiles)
        assertEquals(0, result.filesDiscovered)
        assertEquals("token=copied-value\n", tempDir.resolve("copied.yml").readText())
        assertEquals(
            "token={{ secrets.UNRELATED_TOKEN }}\n",
            tempDir.resolve("not-copied.yml").readText(),
        )
    }

    @Test
    fun `fails closed when unstructured edits lose previous secret locations`() {
        writeServerFile("plugins/example/config.conf", "token={{ secrets.API_TOKEN }}\nsetting=initial\n")

        materializer.materialize(tempDir, mapOf("API_TOKEN" to "old-value"))
        writeServerFile(
            "plugins/example/config.conf",
            "token=old-value\nsetting=server-edited\nnew-token={{ secrets.NEW_TOKEN }}\n",
        )
        val result = runCatching {
            materializer.materialize(
                tempDir,
                mapOf("API_TOKEN" to "new-value", "NEW_TOKEN" to "new-token-value"),
            )
        }

        assertTrue(result.isFailure)
        assertEquals(
            "token=old-value\nsetting=server-edited\nnew-token={{ secrets.NEW_TOKEN }}\n",
            tempDir.resolve("plugins/example/config.conf").readText(),
        )
    }

    @Test
    fun `preserves structured edits while applying newly added placeholders`() {
        writeServerFile(
            "plugins/example/config.yml",
            "token: '{{ secrets.API_TOKEN }}'\nsetting: initial\n",
        )
        materializer.materialize(tempDir, mapOf("API_TOKEN" to "old-value"))
        writeServerFile(
            "plugins/example/config.yml",
            "token: old-value\nsetting: server-edited\nnew-token: '{{ secrets.NEW_TOKEN }}'\n",
        )

        materializer.materialize(
            tempDir,
            mapOf("API_TOKEN" to "new-value", "NEW_TOKEN" to "new-token-value"),
        )

        val values = ConfiguratorType.YML.format.readValues(
            tempDir.resolve("plugins/example/config.yml").readText(),
        ).orEmpty()
        assertEquals("new-value", values[listOf("token")])
        assertEquals("server-edited", values[listOf("setting")])
        assertEquals("new-token-value", values[listOf("new-token")])
    }

    @Test
    fun `rotates an exact materialized occurrence without matching by value`() {
        writeServerFile(
            "credentials.yml",
            "username: '{{ secrets.username }}'\ndatabase: '{{ secrets.database }}'\n",
        )

        materializer.materialize(tempDir, mapOf("username" to "admin", "database" to "admin"))
        val result = materializer.materialize(tempDir, mapOf("username" to "root", "database" to "service"))

        assertEquals(1, result.filesWritten)
        assertEquals(2, result.substitutions)
        assertEquals(
            "username: 'root'\ndatabase: 'service'\n",
            tempDir.resolve("credentials.yml").readText(),
        )
    }

    @Test
    fun `counts written and unchanged files separately`() {
        writeServerFile("first.yml", "token: '{{ secrets.FIRST }}'\n")
        writeServerFile("second.yml", "token: '{{ secrets.SECOND }}'\n")

        val initial = materializer.materialize(tempDir, mapOf("FIRST" to "one", "SECOND" to "two"))
        val repeated = materializer.materialize(tempDir, mapOf("FIRST" to "one", "SECOND" to "two"))
        val rotated = materializer.materialize(tempDir, mapOf("FIRST" to "one", "SECOND" to "rotated"))

        assertEquals(2, initial.filesWritten)
        assertEquals(0, initial.filesUnchanged)
        assertEquals(0, repeated.filesWritten)
        assertEquals(2, repeated.filesUnchanged)
        assertEquals(1, rotated.filesWritten)
        assertEquals(1, rotated.filesUnchanged)
    }

    @Test
    fun `rotates equal-valued secrets by semantic path after persistent restructuring`() {
        writeServerFile(
            "credentials.yml",
            "credentials:\n  username: '{{ secrets.username }}'\n  database: '{{ secrets.database }}'\n" +
                "setting: initial\n",
        )
        materializer.materialize(tempDir, mapOf("username" to "admin", "database" to "admin"))
        writeServerFile(
            "credentials.yml",
            "# server-owned comment\nsetting: server-edited\ncredentials:\n  database: admin\n  username: admin\n",
        )

        val result = materializer.materialize(
            tempDir,
            mapOf("username" to "root", "database" to "service"),
        )

        val values = ConfiguratorType.YML.format.readValues(
            tempDir.resolve("credentials.yml").readText(),
        ).orEmpty()
        assertEquals(1, result.filesWritten)
        assertEquals("root", values[listOf("credentials", "username")])
        assertEquals("service", values[listOf("credentials", "database")])
        assertEquals("server-edited", values[listOf("setting")])
        assertTrue(tempDir.resolve("credentials.yml").readText().contains("# server-owned comment"))
    }

    @Test
    fun `serializes arbitrary secret values safely in structured files`() {
        val file = tempDir.resolve("credentials.yml")
        val secret = "single' double\" slash\\ newline\ncarriage\rreturn\ttab"
        writeServerFile("credentials.yml", "password: '{{ secrets.password }}'\n")

        materializer.materialize(tempDir, mapOf("password" to secret))

        val values = ConfiguratorType.YML.format.readValues(
            file.readText(),
        ).orEmpty()
        assertEquals(secret, values[listOf("password")])
        val editorView = SecretFileReconciler.resolve(file, file.readText())
        val editorValues = ConfiguratorType.YML.format.readValues(
            editorView.contentWithPlaceholders.orEmpty(),
        ).orEmpty()
        assertEquals("{{ secrets.password }}", editorValues[listOf("password")])
        assertFalse(editorView.contentWithPlaceholders.orEmpty().contains(secret))
    }

    @Test
    fun `does not apply raw substitution to a structured file that cannot be parsed`() {
        val template = "{\"password\": {{ secrets.password }}}\n"
        writeServerFile("credentials.json", template)

        val result = runCatching {
            materializer.materialize(tempDir, mapOf("password" to "true"))
        }

        assertTrue(result.isFailure)
        assertEquals(template, tempDir.resolve("credentials.json").readText())
        assertFalse(manifestPath().exists())
    }

    @Test
    fun `recovers a partially written secret rotation from the manifest journal`() {
        writeServerFile("first.yml", "token={{ secrets.FIRST }}\n")
        writeServerFile("second.yml", "token={{ secrets.SECOND }}\n")
        materializer.materialize(tempDir, mapOf("FIRST" to "old-first", "SECOND" to "old-second"))

        val atomicWriter = AtomicSecretFileWriter()
        var writes = 0
        val failingMaterializer = SecretFileMaterializer(
            accessCoordinator = SecretFileAccessCoordinator(),
            fileWriter = SecretFileWriter { plan ->
                if (writes++ == 1) throw IOException("simulated write failure")
                atomicWriter.write(plan)
            },
        )

        val failedRotation = runCatching {
            failingMaterializer.materialize(tempDir, mapOf("FIRST" to "new-first", "SECOND" to "new-second"))
        }

        assertTrue(failedRotation.isFailure)
        assertEquals(2, SecretFileManifestStore.load(tempDir).recordsBeforeWrite.size)
        val contentsAfterFailure = listOf(
            tempDir.resolve("first.yml").readText(),
            tempDir.resolve("second.yml").readText(),
        )
        assertEquals(1, contentsAfterFailure.count { content -> content.contains("new-") })
        assertEquals(1, contentsAfterFailure.count { content -> content.contains("old-") })

        materializer.materialize(tempDir, mapOf("FIRST" to "new-first", "SECOND" to "new-second"))

        assertEquals("token=new-first\n", tempDir.resolve("first.yml").readText())
        assertEquals("token=new-second\n", tempDir.resolve("second.yml").readText())
        assertTrue(SecretFileManifestStore.load(tempDir).recordsBeforeWrite.isEmpty())
    }

    @Test
    fun `records configurator-managed velocity secret by semantic path`() {
        writeServerFile("forwarding.secret", "admin")

        val result = materializer.materialize(
            serverDirectory = tempDir,
            secrets = mapOf("VELOCITY_SECRET" to "admin"),
            configuredBindings = listOf(
                PendingSecretValueBinding(
                    file = tempDir.resolve("forwarding.secret"),
                    binding = SecretValueBinding(
                        type = ConfiguratorType.TXT,
                        configurationPath = emptyList(),
                        templateValue = "{{ secrets.VELOCITY_SECRET }}",
                        materializedValueSha256 = Sha256.hex("admin"),
                        secretKeys = listOf("VELOCITY_SECRET"),
                    ),
                ),
            ),
            placeholderScan = PlaceholderScan.WHEN_MANIFEST_ASKS,
        )

        assertEquals(1, result.managedFiles)
        val record = SecretFileManifestStore.load(tempDir).files[Path.of("forwarding.secret")]
        assertEquals("VELOCITY_SECRET", record?.valueBindings?.single()?.secretKeys?.single())
        assertEquals(ConfiguratorType.TXT, record?.valueBindings?.single()?.type)
        assertTrue(manifestPath().readText().contains("version: 1"))
    }

    @Test
    fun `rejects a configured binding whose semantic path does not exist`() {
        writeServerFile("credentials.yml", "username: admin\n")

        val result = runCatching {
            materializer.materialize(
                serverDirectory = tempDir,
                secrets = mapOf("password" to "admin"),
                configuredBindings = listOf(
                    PendingSecretValueBinding(
                        file = tempDir.resolve("credentials.yml"),
                        binding = SecretValueBinding(
                            type = ConfiguratorType.YML,
                            configurationPath = listOf("password"),
                            templateValue = "{{ secrets.password }}",
                            materializedValueSha256 = Sha256.hex("admin"),
                            secretKeys = listOf("password"),
                        ),
                    ),
                ),
                placeholderScan = PlaceholderScan.WHEN_MANIFEST_ASKS,
            )
        }

        assertTrue(result.isFailure)
        assertFalse(manifestPath().exists())
        assertEquals("username: admin\n", tempDir.resolve("credentials.yml").readText())
    }

    @Test
    fun `creates an empty manifest when no placeholders exist`() {
        writeServerFile("server.properties", "motd=No secrets here\n")

        val result = materializer.materialize(tempDir, emptyMap())

        assertEquals(0, result.managedFiles)
        assertEquals(0, result.filesWritten)
        assertTrue(manifestPath().exists())
    }

    @Test
    fun `ignores the manifest when a copied cache names it`() {
        writeServerFile("credentials.yml", "token={{ secrets.API_TOKEN }}\n")
        materializer.materialize(tempDir, mapOf("API_TOKEN" to "token-value"))

        val result = materializer.materialize(
            serverDirectory = tempDir,
            secrets = mapOf("API_TOKEN" to "token-value"),
            copiedCandidates = listOf(manifestPath()),
            placeholderScan = PlaceholderScan.WHEN_MANIFEST_ASKS,
        )

        assertTrue(result.serverDirectoryFound)
        assertEquals("token=token-value\n", tempDir.resolve("credentials.yml").readText())
    }

    @Test
    fun `fails before writing when any discovered secret is missing`() {
        writeServerFile("first.yml", "value={{ secrets.AVAILABLE }}\n")
        writeServerFile("second.yml", "value={{ secrets.MISSING }}\n")

        val result = runCatching {
            materializer.materialize(tempDir, mapOf("AVAILABLE" to "available-value"))
        }

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Missing secret 'MISSING'"))
        assertEquals("value={{ secrets.AVAILABLE }}\n", tempDir.resolve("first.yml").readText())
        assertEquals("value={{ secrets.MISSING }}\n", tempDir.resolve("second.yml").readText())
        assertFalse(manifestPath().exists())
    }

    @Test
    fun `rejects invalid paths in an existing manifest`() {
        writeManifest("../outside.yml")

        val result = runCatching { materializer.materialize(tempDir, emptyMap()) }

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("escapes the server directory"))
    }

    @Test
    fun `stale manifest entries are removed without recreating files`() {
        writeManifest("missing.yml")

        val result = materializer.materialize(tempDir, emptyMap())

        assertEquals(0, result.managedFiles)
        assertFalse(tempDir.resolve("missing.yml").exists())
        assertFalse(manifestPath().readText().contains("missing.yml"))
    }

    @Test
    fun `keeps unresolved inspection records fail closed across applications`() {
        writeServerFile("credentials.yml", "username=admin\n")
        writeManifest("credentials.yml")

        val result = materializer.materialize(tempDir, emptyMap())

        assertEquals(1, result.managedFiles)
        assertTrue(manifestPath().readText().contains("credentials.yml"))
        assertEquals("username=admin\n", tempDir.resolve("credentials.yml").readText())
    }

    @Test
    fun `does not write plaintext when the protective manifest cannot be saved`(@TempDir externalDirectory: Path) {
        writeServerFile("credentials.yml", "token={{ secrets.API_TOKEN }}\n")
        Files.createSymbolicLink(tempDir.resolve(".simplecloud"), externalDirectory)

        val result = runCatching {
            materializer.materialize(tempDir, mapOf("API_TOKEN" to "plaintext-token"))
        }

        assertTrue(result.isFailure)
        assertEquals(
            "token={{ secrets.API_TOKEN }}\n",
            tempDir.resolve("credentials.yml").readText(),
        )
    }

    private fun writeManifest(vararg paths: String) {
        val secretDirectory = tempDir.resolve(".simplecloud/secrets").createDirectories()
        val fileEntries = paths.joinToString(separator = "\n") { "  - path: '$it'" }
        secretDirectory.resolve("manifest.yml").writeText(
            "version: 1\nfiles:\n$fileEntries\n",
        )
    }

    private fun writeServerFile(relativePath: String, content: String) {
        tempDir.resolve(relativePath).also { it.parent.createDirectories() }.writeText(content)
    }

    private fun manifestPath(): Path = tempDir.resolve(".simplecloud/secrets/manifest.yml")
}
