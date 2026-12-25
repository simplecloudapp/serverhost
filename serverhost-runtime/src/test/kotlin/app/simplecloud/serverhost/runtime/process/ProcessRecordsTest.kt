package app.simplecloud.serverhost.runtime.process

import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.io.TempDir
import org.spongepowered.configurate.BasicConfigurationNode
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class ProcessRecordsTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `a record that can't be read is logged and skipped, and the others are loaded`() {
        val records = ProcessRecords(directory)
        records.save("readable", BasicConfigurationNode.root().also { node -> node.node("nice-id").set("Lobby-1") })
        val brokenFile = directory.resolve("broken.yml")
        Files.writeString(brokenFile, "nice-id: [unclosed")

        val errors = startRecordingErrors(ProcessRecords::class.java)
        val loaded = errors.use { records.loadAll() }

        assertEquals(setOf("readable"), loaded.keys)
        assertEquals(listOf("Failed to read the process record $brokenFile; skipping it"), errors.messages)
    }

    @Test
    fun `a records directory that can't be listed is logged, and there are no records`() {
        // Root may list it anyway.
        assumeFalse(System.getProperty("user.name") == "root")
        val records = ProcessRecords(directory)
        records.save("readable", BasicConfigurationNode.root())

        directory.toFile().setReadable(false)
        val errors = startRecordingErrors(ProcessRecords::class.java)
        val loaded = try {
            errors.use { records.loadAll() }
        } finally {
            directory.toFile().setReadable(true)
        }

        assertEquals(emptyMap(), loaded)
        assertEquals(listOf("Failed to list the process records in $directory"), errors.messages)
    }
}
