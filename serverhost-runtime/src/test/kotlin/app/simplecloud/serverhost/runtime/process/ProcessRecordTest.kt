package app.simplecloud.serverhost.runtime.process

import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Process records stay readable both ways: this serverhost reads the files earlier ones wrote, and writes them in the
 * same form, so an earlier one reads them after a downgrade.
 */
class ProcessRecordTest {

    @TempDir
    lateinit var directory: Path

    private val records by lazy { ProcessRecords(directory) }

    @Test
    fun `reads a screen or tmux record in the format earlier serverhosts wrote`() {
        Files.writeString(
            directory.resolve("server-1.yml"),
            """
            nice-id: Lobby-7
            deployment-type: LOCAL
            server-dir: /srv/lobby-7
            process-id: 4242
            start-time: 1700000000000
            deployed: true
            """.trimIndent(),
        )

        val record = records.load("server-1").readProcessRecord(DeploymentType.DOCKER)

        val expected = ProcessRecord(
            "Lobby-7",
            DeploymentType.LOCAL,
            ProcessRef("4242", 1_700_000_000_000),
            Path.of("/srv/lobby-7"),
        )
        assertEquals(expected, record)
    }

    @Test
    fun `reads a docker record in the format earlier serverhosts wrote`() {
        Files.writeString(
            directory.resolve("server-1.yml"),
            """
            nice-id: Lobby-7
            deployment-type: DOCKER
            server-dir: /srv/lobby-7
            container-id: 3f2a9c
            start-time: 1700000000000
            deployed: true
            """.trimIndent(),
        )

        val record = records.load("server-1").readProcessRecord(DeploymentType.LOCAL)

        assertEquals(ProcessRef("3f2a9c", 1_700_000_000_000), record.ref)
        assertEquals(DeploymentType.DOCKER, record.host)
    }

    // Earlier serverhosts read the PID as a number.
    @Test
    fun `writes a PID as a number under process-id`() {
        val record = ProcessRecord("Lobby-7", DeploymentType.LOCAL, ProcessRef("4242", 1L), Path.of("/srv/lobby-7"))
        val node = BasicConfigurationNode.root()
        node.writeProcessRecord(record)

        records.save("server-1", node)

        val writtenLines = Files.readAllLines(directory.resolve("server-1.yml"))
        assertTrue("process-id: 4242" in writtenLines, writtenLines.toString())
    }

    @Test
    fun `writes a container ID under container-id`() {
        val record = ProcessRecord("Lobby-7", DeploymentType.DOCKER, ProcessRef("3f2a9c", 1L), Path.of("/srv/lobby-7"))
        val node = BasicConfigurationNode.root()
        node.writeProcessRecord(record)

        records.save("server-1", node)

        val writtenLines = Files.readAllLines(directory.resolve("server-1.yml"))
        assertTrue("container-id: 3f2a9c" in writtenLines, writtenLines.toString())
    }

    // The bundled cleanup names the log archive folder `<nice-id>-{{ runtime.process-id }}`.
    @Test
    fun `writes a container's short ID under process-id`() {
        val containerId = "3f2a9c4b5d6e7f8091a2b3c4d5e6f708192a3b4c5d6e7f8091a2b3c4d5e6f7a8"
        val record =
            ProcessRecord("Lobby-7", DeploymentType.DOCKER, ProcessRef(containerId, 1L), Path.of("/srv/lobby-7"))
        val node = BasicConfigurationNode.root()

        node.writeProcessRecord(record)

        assertEquals("3f2a9c4b5d6e", node.node("process-id").string)
        assertEquals(containerId, node.readProcessRecord(DeploymentType.DOCKER).ref.id)
    }

    // A container ID is hexadecimal, so it can have only digits; stored as a number, it would lose its leading zero.
    @Test
    fun `writes a container ID of only digits as a string and reads it back unchanged`() {
        val containerId = "012345678901"
        val record =
            ProcessRecord("Lobby-7", DeploymentType.DOCKER, ProcessRef(containerId, 1L), Path.of("/srv/lobby-7"))
        val node = BasicConfigurationNode.root()
        node.writeProcessRecord(record)

        records.save("server-1", node)
        val readRecord = records.load("server-1").readProcessRecord(DeploymentType.DOCKER)

        assertEquals(containerId, readRecord.ref.id)
    }
}
