package app.simplecloud.serverhost.runtime.secrets.files

import app.simplecloud.serverhost.runtime.secrets.Sha256
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SecretFileMaterializationPlannerTest {

    // The paths don't exist: the planner decides from the snapshot alone.
    @Test
    fun `plans a file from its snapshot without reading files`() {
        val serverDirectory = Path.of("/nonexistent/server")
        val relativePath = Path.of("config.yml")
        val snapshot = SecretFileSnapshot(
            serverDirectory = serverDirectory,
            relativePath = relativePath,
            file = serverDirectory.resolve(relativePath),
            content = "password: \"{{ secrets.PASSWORD }}\"\n",
            manifestRecord = null,
            records = emptyList(),
        )
        val values = SecretExpressionValues(mapOf("PASSWORD" to "hunter2"))

        val plan = SecretFileMaterializationPlanner.plan(snapshot, configuredBindings = emptyList(), values)

        assertEquals("password: \"hunter2\"\n", plan.materializedContent)
        assertEquals(1, plan.substitutions)
        assertEquals(Sha256.hex("password: \"hunter2\"\n"), plan.record.materializedContentSha256)
        assertEquals(listOf(listOf("password")), plan.record.valueBindings.map(SecretValueBinding::configurationPath))
        assertNull(plan.recordBeforeWrite)
    }
}
