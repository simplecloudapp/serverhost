package app.simplecloud.serverhost.runtime.network

/**
 * The credentials the serverhost authenticates with at the controller and NATS, loaded once at startup and passed to
 * everyone who needs them. [toString] hides the secret.
 */
data class NetworkCredentials(
    val networkId: String,
    val networkSecret: String,
) {
    override fun toString(): String = "NetworkCredentials(networkId=$networkId, networkSecret=<hidden>)"
}
