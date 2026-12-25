package app.simplecloud.serverhost.runtime.secrets

import app.simplecloud.serverhost.runtime.secrets.controller.ControllerEnvironmentVariablesGateway
import kotlinx.coroutines.runBlocking
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Loads readable network variables for the `{{ env.<KEY> }}` workflow context, plus the network's ID as
 * `SIMPLECLOUD_NETWORK_ID`, the name the server's environment gives it.
 */
internal class NetworkEnvironmentVariablesProvider(
    private val networkId: String,
    gateway: ControllerEnvironmentVariablesGateway,
    cacheTtl: Duration = 2.seconds,
    failureRetryDelay: Duration = 15.seconds,
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val cache = RefreshingCache(
        description = "network environment variables",
        initialValue = emptyMap(),
        maxAge = cacheTtl,
        retryDelay = failureRetryDelay,
        timeSource = timeSource,
        load = { runBlocking { gateway.listEnvironmentVariables() } },
    )

    fun contextNode(): ConfigurationNode {
        val node = BasicConfigurationNode.root()
        for ((key, value) in cache.get()) {
            node.node(key).set(value)
        }
        // Set last, so that it replaces a network variable of the same name, as the server's environment does.
        node.node(NETWORK_ID_VARIABLE).set(networkId)
        return node
    }

    private companion object {
        const val NETWORK_ID_VARIABLE = "SIMPLECLOUD_NETWORK_ID"
    }
}
