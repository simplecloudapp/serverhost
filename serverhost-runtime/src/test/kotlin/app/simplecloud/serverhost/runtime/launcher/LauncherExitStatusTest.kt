package app.simplecloud.serverhost.runtime.launcher

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Runs the launcher as its own process, since only a process has an exit status.
class LauncherExitStatusTest {

    @TempDir
    lateinit var workingDirectory: Path

    @Test
    fun `exits with status 1 when no network credentials are stored`() {
        val output = workingDirectory.resolve("output.log")
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val classPath = System.getProperty("java.class.path")
        val processBuilder = ProcessBuilder(java, "-cp", classPath, LAUNCHER_CLASS)
            .directory(workingDirectory.toFile())
            .redirectErrorStream(true)
            .redirectOutput(output.toFile())
        // Without the test's environment, the serverhost uses its defaults: no credentials given, none stored.
        processBuilder.environment().clear()

        val process = processBuilder.start()
        val exited = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        process.destroyForcibly()

        val log = output.readText()
        assertTrue(exited, "the launcher exits on its own; it logged: $log")
        assertEquals(1, process.exitValue(), log)
        assertContains(log, "No network credentials are stored in")
    }

    private companion object {
        const val LAUNCHER_CLASS = "app.simplecloud.serverhost.runtime.launcher.LauncherKt"
        const val TIMEOUT_SECONDS = 60L
    }
}
