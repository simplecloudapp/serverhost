package app.simplecloud.serverhost.runtime.secrets.files

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SecretBindingReconciliationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `discovered replacements preserve unresolved secret identities and reject writes`() {
        val replacements = listOf(
            "{{ secrets.NEW }}",
            "{{ env.OLD }}",
            "prefix-{{ secrets.OLD }}",
        )
        val secrets = mapOf("OLD" to "original-secret-value", "NEW" to "replacement-secret-value")
        val environmentVariables = mapOf("OLD" to "environment-value")

        for ((index, replacement) in replacements.withIndex()) {
            val serverDirectory = directory.resolve(index.toString()).createDirectories()
            val file = serverDirectory.resolve("config.yml")
            file.writeText("password: '{{ secrets.OLD }}'\n")
            val materializer = SecretFileMaterializer(SecretFileAccessCoordinator())
            materializer.materialize(serverDirectory, secrets, environmentVariables = environmentVariables)
            val manifest = serverDirectory.resolve(SecretFileManifestStore.relativePath)
            val originalManifest = manifest.readText()
            val serverEdit = "password: '$replacement'\nbackup: original-secret-value\n"
            file.writeText(serverEdit)

            assertFailsWith<IllegalArgumentException> {
                materializer.materialize(serverDirectory, secrets, environmentVariables = environmentVariables)
            }

            assertEquals(serverEdit, file.readText())
            assertEquals(originalManifest, manifest.readText())
            assertNull(SecretFileReconciler.resolve(file, file.readText()).contentWithPlaceholders)
        }
    }

    @Test
    fun `matching templates refresh fingerprints while keeping both namespaces readable as references`() {
        val file = directory.resolve("config.yml")
        val template = "password: '{{ secrets.VALUE }}'\nhost: '{{ env.VALUE }}'\n"
        file.writeText(template)
        val materializer = SecretFileMaterializer(SecretFileAccessCoordinator())

        for (value in listOf("first", "second")) {
            materializer.materialize(
                directory,
                mapOf("VALUE" to "secret-$value"),
                environmentVariables = mapOf("VALUE" to "environment-$value"),
            )

            assertEquals("password: 'secret-$value'\nhost: 'environment-$value'\n", file.readText())
            val view = SecretFileReconciler.resolve(file, file.readText())
            assertEquals(template, view.contentWithPlaceholders)
            assertEquals(
                listOf(SecretExpressionSource.SECRETS, SecretExpressionSource.ENVIRONMENT_VARIABLES),
                view.references.map {
                    it.source
                },
            )
        }
    }
}
