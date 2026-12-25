package app.simplecloud.serverhost.runtime.process

/**
 * A port a container publishes on the same host port. Without [protocols] Docker's default applies.
 */
data class PublishedPort(
    val port: Int,
    val protocols: Set<Protocol> = emptySet(),
) {

    enum class Protocol {
        TCP,
        UDP,
    }
}
