package app.simplecloud.serverhost.runtime

import app.simplecloud.serverhost.runtime.process.DeploymentType
import app.simplecloud.serverhost.runtime.update.ServerhostRestartSettings
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ServerHostSettingsTest {

    @Test
    fun `toString hides the network secret`() {
        val settings = ServerHostSettings(
            networkIdPath = Path.of("network-id.key"),
            networkSecretPath = Path.of("network-secret.key"),
            serverhostIdPath = Path.of("serverhost-id.key"),
            sharedPrivateKeyPath = Path.of("shared-private.key"),
            serverHostIp = "0.0.0.0",
            networkId = "network-1",
            networkSecret = "very-secret-value",
            controllerUrl = "https://controller",
            natsUrl = "wss://nats",
            natsFailoverReconnectAfter = 30.seconds,
            cachePath = Path.of("cache"),
            trustedHttpHosts = emptySet(),
            portRange = 50000..60000,
            deploymentType = DeploymentType.LOCAL,
            multiplexer = "tmux",
            restart = ServerhostRestartSettings(
                updateCommand = "sc restart",
                restartCommand = "sc restart --no-update",
                startupGracePeriod = 10.seconds,
                maxDuration = 5.minutes,
            ),
            fileBrowserHost = "127.0.0.1",
            fileBrowserPort = 18080,
            fileBrowserRoots = listOf(Path.of(".")),
            serverhostGatewayUrl = "https://gateway",
        )

        assertFalse("very-secret-value" in settings.toString())
        assertFalse("very-secret-value" in settings.copy(networkId = "network-2").toString())
        assertContains(settings.toString(), "networkId=network-1")
        assertContains(settings.toString(), "networkSecret=<hidden>")
        assertContains(settings.toString(), "restartCommand=sc restart --no-update,")
    }
}
