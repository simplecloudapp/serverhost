package app.simplecloud.serverhost.runtime.secrets.files

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SecretFileManifestStoreTest {

    @TempDir
    lateinit var serverDirectory: Path

    @Test
    fun `stores each managed path once in the canonical schema`() {
        val path = Path.of("plugins/example/config.yml")
        val manifest = SecretFileManifest(
            files = linkedMapOf(path to SecretFileRecord()),
        )

        SecretFileManifestStore.save(serverDirectory, manifest)

        val content = serverDirectory.resolve(SecretFileManifestStore.relativePath).readText()
        assertEquals(1, Regex("plugins/example/config\\.yml").findAll(content).count())
        assertFalse(content.contains("bindings:"))
        assertEquals(manifest, SecretFileManifestStore.load(serverDirectory))
    }

    @Test
    fun `retains inspection-only records`() {
        val path = Path.of("server.properties")

        SecretFileManifestStore.save(
            serverDirectory,
            SecretFileManifest(files = linkedMapOf(path to SecretFileRecord())),
        )

        assertTrue(path in SecretFileManifestStore.load(serverDirectory).files)
    }

    @Test
    fun `finds the closest server directory with a manifest`() {
        SecretFileManifestStore.save(serverDirectory, SecretFileManifest())
        val nestedDirectory = serverDirectory.resolve("plugins/example").createDirectories()
        val file = nestedDirectory.resolve("config.yml")
        file.writeText("")

        assertEquals(serverDirectory, SecretFileManifestStore.findServerDirectory(file))
        assertEquals(serverDirectory, SecretFileManifestStore.findServerDirectory(nestedDirectory))
        assertEquals(serverDirectory, SecretFileManifestStore.findServerDirectory(serverDirectory))
    }

    @Test
    fun `finds no server directory without a manifest`() {
        val file = serverDirectory.resolve("config.yml")
        file.writeText("")

        assertNull(SecretFileManifestStore.findServerDirectory(file))
    }

    @Test
    fun `writes records sorted by path regardless of insertion order`() {
        val record = SecretFileRecord(materializedContentSha256 = "fingerprint")
        val manifest = SecretFileManifest(
            files = mapOf(Path.of("z.yml") to record, Path.of("a.yml") to record, Path.of("m/b.yml") to record),
            recordsBeforeWrite = mapOf(Path.of("y.yml") to record, Path.of("b.yml") to record),
        )

        SecretFileManifestStore.save(serverDirectory, manifest)

        val content = serverDirectory.resolve(SecretFileManifestStore.relativePath).readText()
        val paths = Regex("path: ([^,}\\s]+)").findAll(content).map { match -> match.groupValues[1] }.toList()
        assertEquals(listOf("a.yml", "m/b.yml", "z.yml", "b.yml", "y.yml"), paths)
        val loaded = SecretFileManifestStore.load(serverDirectory)
        assertEquals(manifest, loaded)
        assertEquals(listOf("a.yml", "m/b.yml", "z.yml"), loaded.files.keys.map(Path::toString))
    }

    @Test
    fun `rejects duplicate paths in a manifest`() {
        val manifestPath = serverDirectory.resolve(SecretFileManifestStore.relativePath)
        manifestPath.parent.createDirectories()
        manifestPath.writeText(
            "version: 1\nenvironment-variables-indexed: true\nfiles:\n  - path: a.yml\n  - path: ./a.yml\n",
        )

        val error = assertFailsWith<IllegalArgumentException> { SecretFileManifestStore.load(serverDirectory) }
        assertEquals("Secret manifest files contains duplicate path: a.yml", error.message)
    }
}
