package app.simplecloud.serverhost.runtime.secrets.files

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretFileManifestManagerTest {

    @TempDir
    lateinit var serverDirectory: Path

    private val manager = SecretFileManifestManager(SecretFileAccessCoordinator())

    private val boundRecord = SecretFileRecord(materializedContentSha256 = "bound")

    @Test
    fun `marks a new placeholder file without touching other records`() {
        saveManifest(files = mapOf(Path.of("other.yml") to boundRecord))
        val file = serverDirectory.resolve("config.yml")
        file.writeText("token: '{{ secrets.TOKEN }}'\n")

        manager.markForInspection(file)

        assertEquals(
            mapOf(Path.of("other.yml") to boundRecord, Path.of("config.yml") to SecretFileRecord()),
            SecretFileManifestStore.load(serverDirectory).files,
        )
    }

    @Test
    fun `removes a path and its descendants from current and previous records`() {
        saveManifest(
            files = mapOf(
                Path.of("plugins/a.yml") to boundRecord,
                Path.of("plugins/nested/b.yml") to boundRecord,
                Path.of("server.properties") to boundRecord,
            ),
            recordsBeforeWrite = mapOf(Path.of("plugins/a.yml") to boundRecord),
        )

        manager.remove(serverDirectory.resolve("plugins"))

        val manifest = SecretFileManifestStore.load(serverDirectory)
        assertEquals(mapOf(Path.of("server.properties") to boundRecord), manifest.files)
        assertTrue(manifest.recordsBeforeWrite.isEmpty())
    }

    @Test
    fun `stages a directory move into the destination manifest`() {
        val otherRecord = SecretFileRecord(materializedContentSha256 = "other")
        saveManifest(
            files = mapOf(
                Path.of("plugins/a.yml") to boundRecord,
                Path.of("plugins/b.yml") to otherRecord,
                Path.of("archive/plugins/a.yml") to otherRecord,
            ),
        )
        serverDirectory.resolve("plugins").createDirectories()

        assertTrue(manager.stageMove(serverDirectory.resolve("plugins"), serverDirectory.resolve("archive/plugins")))

        assertEquals(
            mapOf(
                Path.of("plugins/a.yml") to boundRecord,
                Path.of("plugins/b.yml") to otherRecord,
                Path.of("archive/plugins/a.yml") to boundRecord,
                Path.of("archive/plugins/b.yml") to otherRecord,
            ),
            SecretFileManifestStore.load(serverDirectory).files,
        )
    }

    @Test
    fun `does not stage a move without managed records`() {
        saveManifest(files = mapOf(Path.of("server.properties") to boundRecord))

        assertFalse(manager.stageMove(serverDirectory.resolve("plugins"), serverDirectory.resolve("archive")))
    }

    @Test
    fun `requests discovery on the next application`() {
        saveManifest(files = mapOf(Path.of("server.properties") to boundRecord))

        manager.requestDiscovery(serverDirectory.resolve("server.properties"))

        val manifest = SecretFileManifestStore.load(serverDirectory)
        assertTrue(manifest.discoveryRequired)
        assertEquals(mapOf(Path.of("server.properties") to boundRecord), manifest.files)
    }

    private fun saveManifest(
        files: Map<Path, SecretFileRecord>,
        recordsBeforeWrite: Map<Path, SecretFileRecord> = emptyMap(),
    ) {
        SecretFileManifestStore.save(serverDirectory, SecretFileManifest(files, recordsBeforeWrite))
    }
}
