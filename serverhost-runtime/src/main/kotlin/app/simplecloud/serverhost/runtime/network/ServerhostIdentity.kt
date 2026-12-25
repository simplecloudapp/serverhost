package app.simplecloud.serverhost.runtime.network

/** Who this serverhost is: the credentials of its network and its own ID. Most startup steps need both. */
class ServerhostIdentity(
    val credentials: NetworkCredentials,
    val serverhostId: String,
) {
    val networkId: String get() = credentials.networkId
}
