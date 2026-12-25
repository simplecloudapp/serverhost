package app.simplecloud.serverhost.runtime.test

import app.simplecloud.serverhost.shared.http.Downloader
import app.simplecloud.serverhost.shared.http.GuardedHttpClient
import app.simplecloud.serverhost.shared.http.HttpPolicy

/**
 * A downloader that may reach [trustedHosts] over plain HTTP and on private addresses; all other hosts must use
 * HTTPS and public addresses, like in production.
 */
fun testDownloader(vararg trustedHosts: String): Downloader =
    Downloader(GuardedHttpClient(HttpPolicy(trustedHosts = trustedHosts.toSet())))
