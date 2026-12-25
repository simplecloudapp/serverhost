package app.simplecloud.serverhost.runtime.process

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class InheritedProcessTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `the inherited environment is this process's environment`() {
        assertEquals(System.getenv(), inheritedEnvironment())
    }

    @Test
    fun `starts in the working directory with the extra environment and without input`() {
        val directory = createTempDirectory(tempDir, "inherited-process").toRealPath().toFile()

        val process = startWithInheritedOutput(
            listOf("sh", "-c", "test \"\$(pwd -P)\" = \"\$EXPECTED_DIR\" && test -n \"\$HOME\" && cat"),
            directory,
            mapOf("EXPECTED_DIR" to directory.path),
        )

        assertTrue(process.waitFor(10, TimeUnit.SECONDS))
        assertEquals(0, process.exitValue())
    }
}
