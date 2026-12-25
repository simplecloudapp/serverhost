package app.simplecloud.serverhost.runtime.network

import app.simplecloud.controller.web.apis.NetworksApi
import app.simplecloud.serverhost.runtime.network.FakeControllerClient.Companion.CONNECTION_FAILURE
import app.simplecloud.serverhost.runtime.test.startRecordingErrors
import app.simplecloud.serverhost.runtime.test.startRecordingWarnings
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkCredentialsLoaderTest {

    @TempDir
    lateinit var directory: Path

    private val idPath: Path get() = directory.resolve("keys/network-id.key")
    private val secretPath: Path get() = directory.resolve("keys/network-secret.key")

    private fun loader(
        controller: FakeControllerClient,
        explicitNetworkId: String = "",
        explicitNetworkSecret: String = "",
    ): NetworkCredentialsLoader = NetworkCredentialsLoader(
        NetworksApi("http://controller", controller.client),
        idPath,
        secretPath,
        explicitNetworkId,
        explicitNetworkSecret,
    )

    private fun storeCredentials(networkId: String, networkSecret: String) {
        idPath.parent.toFile().mkdirs()
        idPath.writeText(networkId)
        secretPath.writeText(networkSecret)
    }

    @Test
    fun `uses verified credentials from files`() = runTest {
        storeCredentials(" file-id \n", "file-secret")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(VALID)))

        val credentials = loader(controller).load()

        assertEquals(NetworkCredentials("file-id", "file-secret"), credentials)
        assertEquals(listOf(VERIFY), controller.requestedPaths)
    }

    @Test
    fun `explicit credentials take precedence over files`() = runTest {
        storeCredentials("file-id", "file-secret")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(VALID)))

        val credentials = loader(
            controller,
            explicitNetworkId = "direct-id",
            explicitNetworkSecret = "direct-secret",
        ).load()

        assertEquals(NetworkCredentials("direct-id", "direct-secret"), credentials)
    }

    @Test
    fun `has no credentials when none are stored, without asking the controller`() = runTest {
        val controller = FakeControllerClient(emptyMap())

        val credentials = loader(controller).load()

        assertNull(credentials)
        assertEquals(emptyList(), controller.requestedPaths)
        assertFalse(idPath.exists())
        assertFalse(secretPath.exists())
    }

    @Test
    fun `has no credentials when the controller rejects the stored ones with 401, and keeps the files`() = runTest {
        assertRejectsStoredCredentials(401 to "{}")
    }

    @Test
    fun `has no credentials when the controller can't use the stored ones, and keeps the files`() = runTest {
        assertRejectsStoredCredentials(400 to "{}")
    }

    @Test
    fun `has no credentials when the controller says the stored ones are invalid, and keeps the files`() = runTest {
        assertRejectsStoredCredentials(200 to """{"valid":false}""")
    }

    // `sc setup` only writes the files, which explicit credentials override, so the error points to the variables.
    @Test
    fun `has no credentials when the controller rejects explicit ones`() = runTest {
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(401 to "{}")))
        val loader = loader(controller, explicitNetworkId = "old-id", explicitNetworkSecret = "old-secret")

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val warnings = startRecordingWarnings(ControllerVerdict::class.java)
        val credentials = warnings.use { errors.use { loader.load() } }

        assertNull(credentials)
        assertEquals(listOf(VERIFY), controller.requestedPaths)
        assertFalse(idPath.exists())
        val expected = "The controller rejected the network credentials given by flags, the environment or " +
            "serverhost.properties; check NETWORK_ID and NETWORK_SECRET in the environment and in " +
            "serverhost.properties, or the --network-id and --network-secret flags; they override the files " +
            "`sc setup` writes"
        assertEquals(listOf(expected), errors.messages)
        assertEquals(listOf("The controller rejected the network credentials with status 401"), warnings.messages)
    }

    @Test
    fun `has no credentials when explicit ones are incomplete`() = runTest {
        val controller = FakeControllerClient(emptyMap())

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = errors.use { loader(controller, explicitNetworkId = "direct-id").load() }

        assertNull(credentials)
        assertEquals(emptyList(), controller.requestedPaths)
        val expected = "Only one of the network ID and secret is given by a flag, the environment or " +
            "serverhost.properties, and the other is not stored either; give both, or run `sc setup` to set up " +
            "this serverhost"
        assertEquals(listOf(expected), errors.messages)
    }

    @Test
    fun `uses a stored network id with an explicitly given secret`() = runTest {
        storeCredentials("file-id", "file-secret")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(VALID)))

        val credentials = loader(controller, explicitNetworkSecret = "direct-secret").load()

        assertEquals(NetworkCredentials("file-id", "direct-secret"), credentials)
    }

    @Test
    fun `has no credentials when the controller rejects a stored id with an explicit secret`() = runTest {
        storeCredentials("file-id", "file-secret")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(401 to "{}")))

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = errors.use { loader(controller, explicitNetworkSecret = "direct-secret").load() }

        assertNull(credentials)
        assertEquals(listOf(VERIFY), controller.requestedPaths)
        assertEquals("file-id", idPath.readText())
        assertEquals("file-secret", secretPath.readText())
        val expected = "The controller rejected the network credentials with the network ID stored in $idPath and " +
            "the network secret given by a flag, the environment or serverhost.properties; check NETWORK_SECRET in " +
            "the environment and in serverhost.properties or the --network-secret flag, and the network ID stored " +
            "in $idPath"
        assertEquals(listOf(expected), errors.messages)
    }

    @Test
    fun `names the origin of an explicit id with a stored secret when the controller rejects them`() = runTest {
        storeCredentials("file-id", "file-secret")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(401 to "{}")))

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = errors.use { loader(controller, explicitNetworkId = "direct-id").load() }

        assertNull(credentials)
        val expected = "The controller rejected the network credentials with the network secret stored in " +
            "$secretPath and the network ID given by a flag, the environment or serverhost.properties; check " +
            "NETWORK_ID in the environment and in serverhost.properties or the --network-id flag, and the network " +
            "secret stored in $secretPath"
        assertEquals(listOf(expected), errors.messages)
    }

    @Test
    fun `has no credentials when a stored credential can't be read, and logs one line naming the file`() = runTest {
        storeCredentials("file-id", "file-secret")
        secretPath.deleteExisting()
        secretPath.createDirectories()
        val controller = FakeControllerClient(emptyMap())

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = errors.use { loader(controller).load() }

        assertNull(credentials)
        val error = errors.messages.single()
        assertTrue(error.startsWith("The file $secretPath can't be read by this serverhost: "), error)
        assertEquals(emptyList(), controller.requestedPaths)
        assertEquals("file-id", idPath.readText())
    }

    // A FileSystemException's message starts with the path, which the line names already, so only its reason is shown.
    @Test
    fun `a stored credential that is a symbolic link loop is logged with the reason only`() = runTest {
        storeCredentials("file-id", "file-secret")
        secretPath.deleteExisting()
        val loopPartner = secretPath.resolveSibling("loop-partner")
        Files.createSymbolicLink(secretPath, loopPartner)
        Files.createSymbolicLink(loopPartner, secretPath)
        val controller = FakeControllerClient(emptyMap())

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = errors.use { loader(controller).load() }

        assertNull(credentials)
        val expected = "The file $secretPath can't be read by this serverhost: Too many levels of symbolic links or " +
            "unable to access attributes of symbolic link"
        assertEquals(listOf(expected), errors.messages)
    }

    // The exception's own message would only repeat the path.
    @Test
    fun `a stored credential without read permission is logged as permission denied`() = runTest {
        storeCredentials("file-id", "file-secret")
        val noPermissions = PosixFilePermissions.fromString("---------")
        assumeTrue(secretPath.fileSystem.supportedFileAttributeViews().contains("posix"))
        Files.setPosixFilePermissions(secretPath, noPermissions)
        // Root can read the file anyway.
        assumeFalse(Files.isReadable(secretPath))
        val controller = FakeControllerClient(emptyMap())

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = errors.use { loader(controller).load() }

        assertNull(credentials)
        val expected = "The file $secretPath can't be read by this serverhost: permission denied"
        assertEquals(listOf(expected), errors.messages)
    }

    // A missing file would point to `sc setup`, which registers another serverhost.
    @Test
    fun `stored credentials in a folder that can't be searched are unreadable, not missing`() = runTest {
        storeCredentials("file-id", "file-secret")
        val keysFolder = idPath.parent
        assumeTrue(keysFolder.fileSystem.supportedFileAttributeViews().contains("posix"))
        val readableFolderPermissions = Files.getPosixFilePermissions(keysFolder)
        Files.setPosixFilePermissions(keysFolder, PosixFilePermissions.fromString("rw-------"))
        val controller = FakeControllerClient(emptyMap())

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = try {
            // Root can search the folder anyway.
            assumeFalse(Files.isReadable(idPath))
            errors.use { loader(controller).load() }
        } finally {
            Files.setPosixFilePermissions(keysFolder, readableFolderPermissions)
        }

        assertNull(credentials)
        val expected = "The file $idPath can't be read by this serverhost: permission denied"
        assertEquals(listOf(expected), errors.messages)
        assertEquals(emptyList(), controller.requestedPaths)
    }

    @Test
    fun `keeps the stored credentials when the controller answers 408 until it recovers`() = runTest {
        assertKeepsStoredCredentialsThroughOutage(408 to "{}")
    }

    @Test
    fun `keeps the stored credentials when the controller answers 429 until it recovers`() = runTest {
        assertKeepsStoredCredentialsThroughOutage(429 to "{}")
    }

    @Test
    fun `keeps the stored credentials when the controller answers 500 until it recovers`() = runTest {
        assertKeepsStoredCredentialsThroughOutage(500 to "{}")
    }

    @Test
    fun `keeps the stored credentials when the controller can't be reached until it recovers`() = runTest {
        assertKeepsStoredCredentialsThroughOutage(CONNECTION_FAILURE to "")
    }

    @Test
    fun `keeps the stored credentials when the controller answers 403 until it recovers`() = runTest {
        assertKeepsStoredCredentialsThroughOutage(403 to "{}")
    }

    // Traefik answers 404 while every controller replica is unready.
    @Test
    fun `keeps the stored credentials when the controller answers 404 until it recovers`() = runTest {
        assertKeepsStoredCredentialsThroughOutage(404 to "404 page not found")
    }

    @Test
    fun `each retry logs one line with the controller's answer and the delay`() = runTest {
        val warnings = startRecordingWarnings(ControllerVerdict::class.java)

        warnings.use { assertKeepsStoredCredentialsThroughOutage(403 to "{}") }

        val retried = "The controller answered status 403 to the verification of the network credentials; retrying"
        assertEquals(listOf("$retried in 1s", "$retried in 2s"), warnings.messages)
    }

    @Test
    fun `a retry after the controller can't be reached logs why`() = runTest {
        val warnings = startRecordingWarnings(ControllerVerdict::class.java)

        warnings.use { assertKeepsStoredCredentialsThroughOutage(CONNECTION_FAILURE to "") }

        val retried = "Could not reach the controller to verify the network credentials: connection refused; retrying"
        assertEquals(listOf("$retried in 1s", "$retried in 2s"), warnings.messages)
    }

    @Test
    fun `a retry after an answer that can't be read logs why`() = runTest {
        val warnings = startRecordingWarnings(ControllerVerdict::class.java)

        warnings.use { assertKeepsStoredCredentialsThroughOutage(200 to "<html>Bad gateway</html>") }

        val retried = "Could not read the controller's answer to the verification of the network credentials: "
        assertEquals(2, warnings.messages.size, warnings.messages.toString())
        for (warning in warnings.messages) {
            assertTrue(warning.startsWith(retried), warning)
        }
        assertTrue(warnings.messages.first().endsWith("; retrying in 1s"), warnings.messages.first())
    }

    private suspend fun assertRejectsStoredCredentials(rejection: Pair<Int, String>) {
        storeCredentials("file-id", "file-secret")
        val controller = FakeControllerClient(mapOf(VERIFY to listOf(rejection)))

        val errors = startRecordingErrors(NetworkCredentialsLoader::class.java)
        val credentials = errors.use { loader(controller).load() }

        val expected = "The controller rejected the network credentials stored in $idPath and $secretPath; run " +
            "`sc setup` to set up this serverhost"
        assertEquals(listOf(expected), errors.messages)
        assertNull(credentials)
        assertEquals(listOf(VERIFY), controller.requestedPaths)
        assertEquals("file-id", idPath.readText())
        assertEquals("file-secret", secretPath.readText())
    }

    private suspend fun assertKeepsStoredCredentialsThroughOutage(outage: Pair<Int, String>) {
        storeCredentials("file-id", "file-secret")
        val controller = FakeControllerClient(
            mapOf(VERIFY to listOf(outage, outage, VALID)),
        )

        val credentials = loader(controller).load()

        assertEquals(NetworkCredentials("file-id", "file-secret"), credentials)
        assertEquals(listOf(VERIFY, VERIFY, VERIFY), controller.requestedPaths)
        assertEquals("file-id", idPath.readText())
        assertEquals("file-secret", secretPath.readText())
    }

    private companion object {
        const val VERIFY = "/v0/networks/verify"
        val VALID = 200 to """{"valid":true}"""
    }
}
