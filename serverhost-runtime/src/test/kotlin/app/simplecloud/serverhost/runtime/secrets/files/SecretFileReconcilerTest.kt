package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.configurator.ConfiguratorType
import app.simplecloud.serverhost.runtime.secrets.Sha256
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecretFileReconcilerTest {

    @TempDir
    lateinit var serverDirectory: Path

    private val content = "user=alice\npass=hunter2\n"

    // The file browser shows a file's raw content when the view says it holds no managed secrets. A record that locates
    // nothing must not decide that while another record of the same file locates a secret.
    @Test
    fun `a file that a record locates secrets in stays managed when no view resolves`() {
        val relativePath = Path.of("config.yml")
        val file = serverDirectory.resolve(relativePath)
        file.writeText("password: changed-plaintext\n")
        val bindingRecord = SecretFileRecord(
            valueBindings = listOf(
                SecretValueBinding(
                    type = ConfiguratorType.YML,
                    configurationPath = listOf("password"),
                    templateValue = "{{ secrets.PASSWORD }}",
                    materializedValueSha256 = Sha256.hex("plaintext"),
                    secretKeys = listOf("PASSWORD"),
                ),
            ),
        )
        val manifest = SecretFileManifest(
            files = mapOf(relativePath to SecretFileRecord()),
            recordsBeforeWrite = mapOf(relativePath to bindingRecord),
        )
        serverDirectory.resolve(".simplecloud/secrets").createDirectories()
        SecretFileManifestStore.save(serverDirectory, manifest)

        val view = SecretFileReconciler.resolve(file, "password: changed-plaintext\n")

        assertNull(view.contentWithPlaceholders)
        assertTrue(view.containsManagedSecrets)
    }

    @Test
    fun `restores exact occurrences regardless of their recorded order`() {
        val record = record(
            occurrence("PASS", "{{ secrets.PASS }}", 16, 23),
            occurrence("USER", "{{ secrets.USER }}", 5, 10),
        )

        assertEquals(
            "user={{ secrets.USER }}\npass={{ secrets.PASS }}\n",
            SecretFileReconciler.restoreExact(content, record),
        )
    }

    @Test
    fun `rejects overlapping exact occurrences`() {
        val record = record(
            occurrence("USER", "{{ secrets.USER }}", 5, 10),
            occurrence("OVERLAP", "{{ secrets.OVERLAP }}", 9, 12),
        )

        assertNull(SecretFileReconciler.restoreExact(content, record))
    }

    @Test
    fun `rejects exact occurrences outside the content`() {
        val record = record(occurrence("PASS", "{{ secrets.PASS }}", 16, content.length + 1))

        assertNull(SecretFileReconciler.restoreExact(content, record))
    }

    @Test
    fun `rejects exact occurrences whose value changed`() {
        val record = record(
            occurrence("USER", "{{ secrets.USER }}", 5, 10),
            occurrence("PASS", "{{ secrets.PASS }}", 16, 23, value = "other"),
        )

        assertNull(SecretFileReconciler.restoreExact(content, record))
    }

    private fun record(vararg occurrences: SecretExactOccurrence) = SecretFileRecord(
        materializedContentSha256 = Sha256.hex(content),
        exactOccurrences = occurrences.toList(),
    )

    private fun occurrence(
        key: String,
        placeholder: String,
        start: Int,
        end: Int,
        value: String = content.substring(start, minOf(end, content.length)),
    ) = SecretExactOccurrence(
        secretKey = key,
        placeholder = placeholder,
        start = start,
        end = end,
        materializedValueSha256 = Sha256.hex(value),
    )
}
