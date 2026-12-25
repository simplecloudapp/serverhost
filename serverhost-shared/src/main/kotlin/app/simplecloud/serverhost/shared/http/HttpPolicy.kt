package app.simplecloud.serverhost.shared.http

import java.time.Duration

/**
 * Rules for HTTP requests to URLs that come from outside the serverhost: blueprint server URLs, plugins,
 * configurators and workflow uploads.
 *
 * By default a request must use HTTPS and may only connect to public addresses. [trustedHosts] is the escape hatch
 * for internal hosts such as mirrors: these may also be reached over plain HTTP and on private addresses.
 */
data class HttpPolicy(
    val trustedHosts: Set<String>,
    val maxDownloadBytes: Long = DEFAULT_MAX_DOWNLOAD_BYTES,
    val downloadTimeout: Duration = DEFAULT_DOWNLOAD_TIMEOUT,
) {

    init {
        require(maxDownloadBytes > 0) { "maxDownloadBytes must be positive" }
        require(downloadTimeout > Duration.ZERO) { "downloadTimeout must be positive" }
    }

    private val normalizedTrustedHosts = trustedHosts.map(::normalizeHost).toSet()

    fun isTrusted(host: String): Boolean {
        val normalizedHost = normalizeHost(host)
        return normalizedHost in normalizedTrustedHosts
    }

    companion object {
        private fun normalizeHost(host: String): String {
            val trimmed = host.trim()
            val withoutBrackets = trimmed.removeSurrounding("[", "]")
            return withoutBrackets.lowercase()
        }

        const val DEFAULT_MAX_DOWNLOAD_BYTES: Long = 1024L * 1024 * 1024
        val DEFAULT_DOWNLOAD_TIMEOUT: Duration = Duration.ofMinutes(10)

        /**
         * Shown with refused requests so operators know how to allow an internal host.
         */
        const val TRUSTED_HOSTS_HINT: String =
            "To allow an internal host such as a mirror, add it to the trusted HTTP hosts (TRUSTED_HTTP_HOSTS)."

        /**
         * Parses a comma-separated list of trusted hosts, as given on the command line.
         */
        fun parseTrustedHosts(value: String): Set<String> {
            return value.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
    }
}
