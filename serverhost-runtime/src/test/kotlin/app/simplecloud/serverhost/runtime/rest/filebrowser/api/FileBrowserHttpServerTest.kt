package app.simplecloud.serverhost.runtime.rest.filebrowser.api

import app.simplecloud.serverhost.runtime.rest.controller.ControllerTokenVerifier
import app.simplecloud.serverhost.runtime.rest.filebrowser.api.FileBrowserTestServer.Companion.acceptingControllerClient
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.TestFileBrowser
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.test.testServerDirectories
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FileBrowserHttpServerTest {

    @TempDir
    lateinit var directory: Path

    @Test
    fun `a disabled file browser creates no folders`() {
        val root = directory.resolve("root")
        val cache = directory.resolve("cache")
        val fileBrowser = fileBrowser(root, cache, port = 0)

        val started = fileBrowser.start()

        assertFalse(started)
        assertFalse(root.exists())
        assertFalse(cache.exists())
    }

    // FileBrowserTestServer installs the file browser like start does, with its cache below the root.
    @Test
    fun `starting the file browser creates the root folders and the upload folder`() {
        val root = directory.resolve("root")

        FileBrowserTestServer(root).use {
            assertTrue(root.isDirectory())
            assertTrue(root.resolve("cache/.simplecloud/file-browser-uploads").isDirectory())
        }
    }

    private fun fileBrowser(root: Path, cache: Path, port: Int): FileBrowserHttpServer = FileBrowserHttpServer(
        host = "127.0.0.1",
        port = port,
        roots = listOf(root),
        cachePath = cache,
        tokenVerifier = ControllerTokenVerifier("http://controller.test", acceptingControllerClient()),
        networkId = FileBrowserTestServer.NETWORK_ID,
        serverhostId = FileBrowserTestServer.SERVERHOST_ID,
        deployments = TestFileBrowser.noopDeployments(directory),
        serverDirectories = testServerDirectories(directory),
        secretFileAccessCoordinator = SecretFileAccessCoordinator(),
        installDirectory = root,
    )
}
