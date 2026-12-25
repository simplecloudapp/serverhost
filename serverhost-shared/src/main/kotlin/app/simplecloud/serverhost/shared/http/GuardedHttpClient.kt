package app.simplecloud.serverhost.shared.http

import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Sends HTTP requests to URLs that come from outside the serverhost, following the [HttpPolicy]: HTTPS only and
 * public addresses only, unless the host is trusted.
 *
 * Redirects are never followed. Callers that want them send a new request for each hop, so every hop is checked.
 */
class GuardedHttpClient internal constructor(
    val policy: HttpPolicy,
    baseClient: OkHttpClient,
) {

    constructor(policy: HttpPolicy) : this(policy, OkHttpClient())

    // Each client gets its own connection pool: OkHttp ignores the socket factory when it reuses a pooled
    // connection, so a shared pool would let the public client use a connection to a trusted private host.
    private val trustedClient = configure(baseClient).build()

    private val publicClient = configure(baseClient)
        .socketFactory(PublicAddressSocketFactory())
        .build()

    /**
     * Sends [request] and returns the response, which the caller must close. [timeout] limits the whole call
     * including reading the body; [Duration.ZERO] means no limit. A failure names the URL as [urlInMessages], which
     * the caller chooses to leave out what may hold a secret, such as the query ([nameInMessages]) or also the path
     * ([HttpUrl.redact]).
     */
    fun execute(request: Request, timeout: Duration, urlInMessages: String): Response {
        val call = clientFor(request.url, urlInMessages).newCall(request)
        call.timeout().timeout(timeout.toNanos(), TimeUnit.NANOSECONDS)
        try {
            return call.execute()
        } catch (exception: IOException) {
            throw failure(urlInMessages, exception)
        }
    }

    /**
     * Describes a failed request to the URL named [urlInMessages]. OkHttp reports the first address it failed to
     * connect to and attaches the failures for the other addresses as suppressed exceptions, so all of them are named.
     */
    internal fun failure(urlInMessages: String, exception: IOException): HttpTransferException {
        val causes = listOf(exception) + exception.suppressed
        val reasons = causes.joinToString("; ") { it.message ?: it.javaClass.simpleName }
        val hint = when {
            causes.any { it is HttpTransferException } -> " ${HttpPolicy.TRUSTED_HOSTS_HINT}"
            else -> ""
        }
        return HttpTransferException("Request to $urlInMessages failed: $reasons.$hint", exception)
    }

    private fun clientFor(url: HttpUrl, urlInMessages: String): OkHttpClient {
        return when {
            policy.isTrusted(url.host) -> trustedClient

            url.isHttps -> publicClient

            else -> throw HttpTransferException(
                "Refusing to request $urlInMessages: only HTTPS is allowed. ${HttpPolicy.TRUSTED_HOSTS_HINT}",
            )
        }
    }

    private fun configure(baseClient: OkHttpClient): OkHttpClient.Builder {
        // System proxies are ignored: through a proxy the serverhost cannot see which address a request reaches.
        return baseClient.newBuilder()
            .connectionPool(ConnectionPool())
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(CONNECT_TIMEOUT)
            .readTimeout(READ_TIMEOUT)
            .writeTimeout(WRITE_TIMEOUT)
            .callTimeout(Duration.ZERO)
    }

    companion object {
        private val CONNECT_TIMEOUT = Duration.ofSeconds(10)
        private val READ_TIMEOUT = Duration.ofSeconds(30)
        private val WRITE_TIMEOUT = Duration.ofMinutes(5)
    }
}
