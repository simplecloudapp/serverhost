package app.simplecloud.serverhost.runtime.network

import app.simplecloud.controller.web.infrastructure.ApiClient
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

/**
 * Creates the HTTP client for the controller's network-scoped APIs, which sends the network credential of
 * [credentials] with every request. It shares the connections and settings of [baseClient].
 */
internal fun createControllerHttpClient(
    credentials: NetworkCredentials,
    baseClient: OkHttpClient = ApiClient.defaultClient,
): OkHttpClient {
    val networkCredential = credentials.networkSecret
    val builder = baseClient.newBuilder()
    builder.addInterceptor { chain -> proceedWithNetworkCredential(chain, networkCredential) }
    return builder.build()
}

private fun proceedWithNetworkCredential(chain: Interceptor.Chain, networkCredential: String): Response {
    val request = chain.request()
    val requestBuilder = request.newBuilder()
    requestBuilder.header("X-Network-Credential", networkCredential)
    val requestWithCredential = requestBuilder.build()
    return chain.proceed(requestWithCredential)
}
