package app.simplecloud.serverhost.shared.http

import okhttp3.HttpUrl

/**
 * This URL as log and failure messages name a download: scheme, host, port and path, without the query, the fragment
 * and the user info, which may hold a secret such as a token. The path stays, so that a message says which file
 * failed.
 */
fun HttpUrl.nameInMessages(): String {
    val builder = newBuilder()
    builder.query(null)
    builder.fragment(null)
    builder.username("")
    builder.password("")
    return builder.build().toString()
}
