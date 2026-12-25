package app.simplecloud.serverhost.runtime

import app.simplecloud.serverhost.runtime.process.Platform

/**
 * Why the serverhost can't run on [platform], or null if it can. Windows is not supported: no start wrapper is built
 * for it, screen and tmux don't exist there, and the CLI publishes no Windows package. WSL runs the Linux build.
 */
internal fun findUnsupportedPlatformReason(platform: Platform): String? {
    return when (platform.os) {
        "windows" -> "Windows is not supported; run the serverhost on Linux or macOS, or in WSL"
        else -> null
    }
}
