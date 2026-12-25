package app.simplecloud.serverhost.runtime.network

import app.simplecloud.serverhost.runtime.network.FakeControllerClient.Companion.CONNECTION_FAILURE
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerhostIdLoaderTest {

    @TempDir
    lateinit var directory: Path

    private val idPath: Path get() = directory.resolve("keys/serverhost-id.key")

    private fun loader(controller: FakeControllerClient): ServerhostIdLoader = ServerhostIdLoader(
        controllerUrl = "http://controller",
        credentials = NetworkCredentials("test-network", "test-secret"),
        serverhostIdPath = idPath,
        baseHttpClient = controller.client,
    )

    private fun storeServerhostId(serverhostId: String) {
        idPath.parent.toFile().mkdirs()
        idPath.writeText(serverhostId)
    }

    @Test
    fun `uses a verified serverhost id from the file`() = runTest {
        storeServerhostId("existing-host\n")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(VALID)))

        val serverhostId = loader(controller).load()

        assertEquals("existing-host", serverhostId)
        assertEquals(listOf(VERIFY), controller.requestedPaths)
    }

    @Test
    fun `has no serverhost id when none is stored, without asking the controller`() = runTest {
        val controller = FakeControllerClient(emptyMap())

        val errors = startRecordingErrors(ServerhostIdLoader::class.java)
        val serverhostId = errors.use { loader(controller).load() }

        assertNull(serverhostId)
        assertEquals(emptyList(), controller.requestedPaths)
        assertFalse(idPath.exists())
        val expected = "No serverhost ID is stored in $idPath; run `sc setup` to set up this serverhost"
        assertEquals(listOf(expected), errors.messages)
    }

    @Test
    fun `has no serverhost id when the controller says the stored id is invalid`() = runTest {
        assertRejectsStoredId(200 to """{"valid":false}""")
    }

    @Test
    fun `has no serverhost id when the controller can't use the stored id`() = runTest {
        assertRejectsStoredId(400 to "{}")
    }

    @Test
    fun `has no serverhost id when the controller rejects the network credential`() = runTest {
        assertRejectsStoredId(401 to "{}")
    }

    @Test
    fun `has no serverhost id when the controller doesn't know the stored id`() = runTest {
        assertRejectsStoredId(404 to CONTROLLER_NOT_FOUND)
    }

    // Traefik answers so while no controller replica is ready.
    @Test
    fun `keeps the stored id through a 404 without the controller's error until it recovers`() = runTest {
        assertKeepsStoredIdThroughOutage(404 to "404 page not found")
    }

    @Test
    fun `keeps the stored id through a 404 with a JSON body that isn't the controller's error`() = runTest {
        assertKeepsStoredIdThroughOutage(404 to "{}")
    }

    @Test
    fun `has no serverhost id when the stored id can't be read, and logs one line naming the file`() = runTest {
        idPath.createDirectories()
        val controller = FakeControllerClient(emptyMap())

        val errors = startRecordingErrors(ServerhostIdLoader::class.java)
        val serverhostId = errors.use { loader(controller).load() }

        assertNull(serverhostId)
        val error = errors.messages.single()
        assertTrue(error.startsWith("The file $idPath can't be read by this serverhost: "), error)
        assertEquals(emptyList(), controller.requestedPaths)
    }

    @Test
    fun `keeps the stored id when the controller answers 403 until it recovers`() = runTest {
        assertKeepsStoredIdThroughOutage(403 to "{}")
    }

    @Test
    fun `keeps the stored id when the controller answers 408 until it recovers`() = runTest {
        assertKeepsStoredIdThroughOutage(408 to "{}")
    }

    @Test
    fun `keeps the stored id when the controller answers 429 until it recovers`() = runTest {
        assertKeepsStoredIdThroughOutage(429 to "{}")
    }

    @Test
    fun `keeps the stored id when the controller's answer can't be read until it recovers`() = runTest {
        assertKeepsStoredIdThroughOutage(200 to "<html>Bad gateway</html>")
    }

    @Test
    fun `keeps the stored id when the controller answers 500 until it recovers`() = runTest {
        assertKeepsStoredIdThroughOutage(500 to "{}")
    }

    @Test
    fun `keeps the stored id when the controller can't be reached until it recovers`() = runTest {
        assertKeepsStoredIdThroughOutage(CONNECTION_FAILURE to "")
    }

    private suspend fun assertRejectsStoredId(rejection: Pair<Int, String>) {
        storeServerhostId("existing-host")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(rejection)))

        val errors = startRecordingErrors(ServerhostIdLoader::class.java)
        val serverhostId = errors.use { loader(controller).load() }

        val expected = "The controller rejected the serverhost ID stored in $idPath; run `sc setup` to set up this " +
            "serverhost"
        assertEquals(listOf(expected), errors.messages)
        assertNull(serverhostId)
        assertEquals(listOf(VERIFY), controller.requestedPaths)
        assertEquals("existing-host", idPath.readText())
    }

    private suspend fun assertKeepsStoredIdThroughOutage(outage: Pair<Int, String>) {
        storeServerhostId("existing-host")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(outage, outage, VALID)))

        val serverhostId = loader(controller).load()

        assertEquals("existing-host", serverhostId)
        assertEquals(listOf(VERIFY, VERIFY, VERIFY), controller.requestedPaths)
        assertEquals("existing-host", idPath.readText())
    }

    private companion object {
        const val VERIFY = "/v0/serverhosts/verify"
        val VALID = 200 to """{"valid":true}"""

        // What the controller's respondWithError writes for an ID it doesn't know.
        const val CONTROLLER_NOT_FOUND = """{"error":"Serverhost not found"}""" + "\n"
    }
}
