package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EnvironmentVariableMaterializationTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `existing manifests discover environment placeholders once after upgrading`() {
        val manifest = directory.resolve(SecretFileManifestStore.relativePath)
        manifest.parent.createDirectories()
        manifest.writeText("version: 1\nfiles: []\n")
        val file = directory.resolve("env.txt")
        file.writeText("{{env.X}}")

        val first = SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(
            directory,
            emptyMap(),
            environmentVariables = mapOf("X" to "old"),
        )
        assertEquals(1, first.filesDiscovered)
        assertEquals("old", file.readText())

        directory.resolve("unlisted.conf").writeText("{{ env.MISSING }}")
        val second = SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(
            directory,
            emptyMap(),
            environmentVariables = mapOf("X" to "new"),
        )
        assertEquals(0, second.filesDiscovered)
        assertEquals("new", file.readText())
    }

    @Test
    fun `materializes both stores and restores their distinct references after restarting`() {
        val file = directory.resolve("config.conf")
        val template = "secret={{ secrets.HOST }}\nenvironment={{ env.HOST }}\nempty={{env.X}}\n"
        file.writeText(template)
        SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(
            directory,
            mapOf("HOST" to "secret-value"),
            environmentVariables = mapOf("HOST" to "first-host", "X" to ""),
        )
        assertEquals("secret=secret-value\nenvironment=first-host\nempty=\n", file.readText())
        assertEquals(template, SecretFileReconciler.resolve(file, file.readText()).contentWithPlaceholders)

        SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(
            directory,
            mapOf("HOST" to "new-secret"),
            environmentVariables = mapOf("HOST" to "second-host", "X" to "filled"),
        )
        assertEquals("secret=new-secret\nenvironment=second-host\nempty=filled\n", file.readText())
        val view = SecretFileReconciler.resolve(file, file.readText())
        assertEquals(template, view.contentWithPlaceholders)
        assertEquals(
            listOf(
                SecretExpressionSource.SECRETS,
                SecretExpressionSource.ENVIRONMENT_VARIABLES,
                SecretExpressionSource.ENVIRONMENT_VARIABLES,
            ),
            view.references.map {
                it.source
            },
        )
        val manifest = directory.resolve(SecretFileManifestStore.relativePath).readText()
        assertFalse(manifest.contains("second-host"))
        assertFalse(manifest.contains("new-secret"))
    }

    @Test
    fun `escapes environment values in structured files and preserves server edits on refresh`() {
        val file = directory.resolve("config.yml")
        file.writeText("host: '{{ env.HOST }}'\nsetting: original\n")
        val value = "host's \"quoted\" name\nsecond line"
        SecretFileMaterializer(
            SecretFileAccessCoordinator(),
        ).materialize(directory, emptyMap(), environmentVariables = mapOf("HOST" to value))
        assertEquals(value, ConfiguratorType.YML.format.readValues(file.readText())?.get(listOf("host")))
        file.writeText(file.readText().replace("setting: original", "setting: edited"))

        SecretFileMaterializer(
            SecretFileAccessCoordinator(),
        ).materialize(directory, emptyMap(), environmentVariables = mapOf("HOST" to "updated"))
        val values = ConfiguratorType.YML.format.readValues(file.readText())
        assertEquals("updated", values?.get(listOf("host")))
        assertEquals("edited", values?.get(listOf("setting")))
        val view = SecretFileReconciler.resolve(file, file.readText())
        assertTrue(view.contentWithPlaceholders.orEmpty().contains("{{ env.HOST }}"))
        assertEquals(SecretExpressionSource.ENVIRONMENT_VARIABLES, view.references.single().source)
    }

    @Test
    fun `environment values containing placeholders are literal on every application`() {
        val file = directory.resolve("config.conf")
        file.writeText("host={{ env.HOST }}")
        repeat(2) {
            SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(
                directory,
                mapOf("PASSWORD" to "must-not-substitute"),
                environmentVariables = mapOf("HOST" to "{{ secrets.PASSWORD }}"),
            )
            assertEquals("host={{ secrets.PASSWORD }}", file.readText())
        }
    }

    @Test
    fun `missing environment values fail before writing any files even when a secret shares the key`() {
        val secret = directory.resolve("secret.conf")
        val environment = directory.resolve("environment.conf")
        secret.writeText("token={{ secrets.HOST }}")
        environment.writeText("host={{ env.HOST }}")

        val error = assertFailsWith<IllegalArgumentException> {
            SecretFileMaterializer(SecretFileAccessCoordinator()).materialize(directory, mapOf("HOST" to "secret"))
        }
        assertTrue(error.message.orEmpty().contains("Missing environment variable 'HOST'"))
        assertEquals("token={{ secrets.HOST }}", secret.readText())
        assertEquals("host={{ env.HOST }}", environment.readText())
    }
}
