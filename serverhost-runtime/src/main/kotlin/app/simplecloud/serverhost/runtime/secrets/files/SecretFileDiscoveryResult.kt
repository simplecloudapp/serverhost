package app.simplecloud.serverhost.runtime.secrets.files

import java.nio.file.Path

internal data class SecretFileDiscoveryResult(
    val paths: Set<Path>,
    val complete: Boolean,
)
