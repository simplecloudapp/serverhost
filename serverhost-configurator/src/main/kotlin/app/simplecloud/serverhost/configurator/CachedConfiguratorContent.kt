package app.simplecloud.serverhost.configurator

import java.time.Instant

internal data class CachedConfiguratorContent(
    val result: Result<String>,
    val expiresAt: Instant,
)
