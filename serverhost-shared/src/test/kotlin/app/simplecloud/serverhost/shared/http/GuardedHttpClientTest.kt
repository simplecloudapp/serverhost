package app.simplecloud.serverhost.shared.http

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.net.InetAddress
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class GuardedHttpClientTest {

    @Test
    fun `untrusted hosts cannot reuse an HTTP2 connection opened to a trusted private host`() {
        // One certificate is valid for both names, so OkHttp would coalesce both onto one HTTP/2 connection.
        val authority = HeldCertificate.Builder().certificateAuthority(0).build()
        val certificate = HeldCertificate.Builder()
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .signedBy(authority)
            .build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(authority.certificate).build()
        val localhost = InetAddress.getByName("127.0.0.1")
        val baseClient = OkHttpClient.Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .dns(
                dns { host ->
                    when (host) {
                        "localhost" -> listOf(localhost)
                        else -> Dns.SYSTEM.lookup(host)
                    }
                },
            )
            .build()
        val client = GuardedHttpClient(HttpPolicy(trustedHosts = setOf("localhost")), baseClient)

        MockWebServer().use { server ->
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
            server.enqueue(MockResponse().setBody("trusted"))
            server.enqueue(MockResponse().setBody("private"))
            server.start(localhost, 0)

            // Built by hand because MockWebServer.url() may name the host by a reverse lookup.
            val trusted = client.execute(request(url("localhost", server.port)), TIMEOUT, SHOWN_URL)
            trusted.use {
                assertEquals(Protocol.HTTP_2, it.protocol)
                assertEquals("trusted", it.body?.string())
            }
            val failure = assertFailsWith<HttpTransferException> {
                client.execute(request(url("127.0.0.1", server.port)), TIMEOUT, SHOWN_URL).close()
            }

            assertContains(failure.message.orEmpty(), "not a public address")
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `names every refused address of a host`() {
        val baseClient = OkHttpClient.Builder()
            .dns(dns { listOf(InetAddress.getByName("10.0.0.1"), InetAddress.getByName("127.0.0.1")) })
            .build()
        val client = GuardedHttpClient(HttpPolicy(trustedHosts = emptySet()), baseClient)

        val failure = assertFailsWith<HttpTransferException> {
            client.execute(request("https://mirror.example/file.jar"), TIMEOUT, SHOWN_URL).close()
        }

        assertContains(failure.message.orEmpty(), "10.0.0.1")
        assertContains(failure.message.orEmpty(), "127.0.0.1")
        assertContains(failure.message.orEmpty(), "TRUSTED_HTTP_HOSTS")
    }

    @Test
    fun `a failure names the URL the way the caller asked`() {
        val baseClient = OkHttpClient.Builder()
            .dns(dns { listOf(InetAddress.getByName("10.0.0.1")) })
            .build()
        val client = GuardedHttpClient(HttpPolicy(trustedHosts = emptySet()), baseClient)
        val secretUrl = "https://mirror.example/hooks/path-secret/file.jar?token=query-secret"

        val refused = assertFailsWith<HttpTransferException> {
            client.execute(request(secretUrl), TIMEOUT, SHOWN_URL).close()
        }
        val notHttps = assertFailsWith<HttpTransferException> {
            client.execute(request(secretUrl.replace("https:", "http:")), TIMEOUT, SHOWN_URL).close()
        }

        for (failure in listOf(refused, notHttps)) {
            val message = failure.message.orEmpty()
            assertContains(message, SHOWN_URL)
            assertFalse("path-secret" in message, message)
            assertFalse("query-secret" in message, message)
        }
    }

    private fun dns(lookup: (String) -> List<InetAddress>): Dns {
        return object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = lookup(hostname)
        }
    }

    private fun url(host: String, port: Int): HttpUrl {
        return HttpUrl.Builder().scheme("https").host(host).port(port).build()
    }

    private fun request(url: HttpUrl): Request = Request.Builder().url(url).build()

    private fun request(url: String): Request = Request.Builder().url(url).build()

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(10)
        const val SHOWN_URL = "https://mirror.example/..."
    }
}
