package app.simplecloud.serverhost.runtime.secrets.files

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class SecretFileReferenceTest {

    // The dashboard reads these names, so the enum must keep the strings the reference used before.
    @Test
    fun `a reference names its source as the workflow context section`() {
        val secretReference = SecretFileReference("TOKEN", SecretFileReferenceStatus.RESOLVED)
        val environmentReference = secretReference.copy(source = SecretExpressionSource.ENVIRONMENT_VARIABLES)
        val json = Json { encodeDefaults = true }

        assertEquals(
            """{"secret":"TOKEN","status":"resolved","configurationPath":null,"source":"secrets"}""",
            json.encodeToString(SecretFileReference.serializer(), secretReference),
        )
        assertEquals(
            """{"secret":"TOKEN","status":"resolved","configurationPath":null,"source":"env"}""",
            json.encodeToString(SecretFileReference.serializer(), environmentReference),
        )
    }
}
