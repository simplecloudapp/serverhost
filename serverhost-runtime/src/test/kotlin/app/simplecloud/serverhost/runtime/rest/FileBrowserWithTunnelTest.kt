package app.simplecloud.serverhost.runtime.rest

import app.simplecloud.serverhost.runtime.network.ServerhostIdentity
import app.simplecloud.serverhost.runtime.rest.filebrowser.storage.TestFileBrowser
import app.simplecloud.serverhost.runtime.secrets.files.SecretFileAccessCoordinator
import app.simplecloud.serverhost.runtime.test.TEST_NETWORK_CREDENTIALS
import app.simplecloud.serverhost.runtime.test.testServerDirectories
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFailsWith

class FileBrowserWithTunnelTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `does not start the tunnel when the file browser fails to start, and returns`() {
        val cache = Files.createTempDirectory(tempDir, "file-browser-tunnel-cache")
        ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { occupiedPort ->
            ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { gateway ->
                gateway.soTimeout = GATEWAY_WAIT_MILLIS
                val fileBrowserWithTunnel = FileBrowserWithTunnel(
                    host = "127.0.0.1",
                    port = occupiedPort.localPort,
                    roots = listOf(Path.of(".").toAbsolutePath().normalize()),
                    cachePath = cache,
                    controllerUrl = "http://controller.test",
                    gatewayUrl = "http://127.0.0.1:${gateway.localPort}",
                )

                fileBrowserWithTunnel.start(
                    ServerhostIdentity(TEST_NETWORK_CREDENTIALS, "serverhost-1"),
                    TestFileBrowser.noopDeployments(cache),
                    testServerDirectories(cache),
                    SecretFileAccessCoordinator(),
                )

                assertFailsWith<SocketTimeoutException>("the tunnel connected to the gateway") {
                    gateway.accept().close()
                }
            }
        }
    }

    private companion object {
        const val GATEWAY_WAIT_MILLIS = 2_000
    }
}
