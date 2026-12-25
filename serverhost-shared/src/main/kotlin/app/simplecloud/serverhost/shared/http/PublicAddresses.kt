package app.simplecloud.serverhost.shared.http

import java.math.BigInteger
import java.net.InetAddress

/**
 * Decides whether an address is publicly routable, so requests cannot reach the serverhost itself, its local
 * network or cloud metadata endpoints.
 */
object PublicAddresses {

    private const val IPV4_BYTES = 4
    private const val IPV6_EMBEDDED_IPV4_OFFSET = 12
    private const val SIX_TO_FOUR_IPV4_OFFSET = 2

    private val blockedIpv4 = listOf(
        "0.0.0.0/8", // "this network", includes the unspecified address
        "10.0.0.0/8", // private
        "100.64.0.0/10", // carrier-grade NAT
        "127.0.0.0/8", // loopback
        "169.254.0.0/16", // link-local, includes cloud metadata at 169.254.169.254
        "172.16.0.0/12", // private
        "192.0.0.0/24", // IETF protocol assignments
        "192.0.2.0/24", // documentation
        "192.88.99.0/24", // 6to4 relay anycast
        "192.168.0.0/16", // private
        "198.18.0.0/15", // benchmarking
        "198.51.100.0/24", // documentation
        "203.0.113.0/24", // documentation
        "224.0.0.0/4", // multicast
        "240.0.0.0/4", // reserved, includes broadcast
    ).map(Cidr::parse)

    // Everything outside global unicast (loopback, unspecified, link-local, ULA fc00::/7, multicast, ...) is blocked.
    private val globalUnicastIpv6 = Cidr.parse("2000::/3")
    private val blockedIpv6 = listOf(
        "2001::/23", // IETF protocol assignments, includes Teredo, benchmarking and ORCHID
        "2001:db8::/32", // documentation
        "3fff::/20", // documentation
    ).map(Cidr::parse)

    // Forms that embed an IPv4 address in the last four bytes are judged by that IPv4 address.
    // ::ffff:0:0/96 is built from bytes because InetAddress turns IPv4-mapped literals into plain IPv4 addresses.
    private val ipv4MappedIpv6 = Cidr.of(ByteArray(10) + byteArrayOf(-1, -1, 0, 0, 0, 0), 96)
    private val ipv4CompatibleIpv6 = Cidr.parse("::/96")
    private val nat64Ipv6 = Cidr.parse("64:ff9b::/96")
    private val sixToFourIpv6 = Cidr.parse("2002::/16")

    fun isPublic(address: InetAddress): Boolean {
        val bytes = address.address
        return when (bytes.size) {
            IPV4_BYTES -> isPublicIpv4(bytes)
            else -> isPublicIpv6(bytes)
        }
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        return blockedIpv4.none { it.contains(bytes) }
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        return when {
            ipv4MappedIpv6.contains(bytes) || ipv4CompatibleIpv6.contains(bytes) || nat64Ipv6.contains(bytes) ->
                isPublicIpv4(bytes.copyOfRange(IPV6_EMBEDDED_IPV4_OFFSET, bytes.size))

            sixToFourIpv6.contains(bytes) ->
                isPublicIpv4(bytes.copyOfRange(SIX_TO_FOUR_IPV4_OFFSET, SIX_TO_FOUR_IPV4_OFFSET + IPV4_BYTES))

            else -> globalUnicastIpv6.contains(bytes) && blockedIpv6.none { it.contains(bytes) }
        }
    }

    private class Cidr(
        private val size: Int,
        private val prefixLength: Int,
        private val networkPrefix: BigInteger,
    ) {

        fun contains(address: ByteArray): Boolean {
            return address.size == size && prefixOf(address, prefixLength) == networkPrefix
        }

        companion object {
            fun parse(notation: String): Cidr {
                val (address, prefixLength) = notation.split("/")
                // Only ever called with literals, so this never does a DNS lookup.
                return of(InetAddress.getByName(address).address, prefixLength.toInt())
            }

            fun of(network: ByteArray, prefixLength: Int): Cidr {
                return Cidr(network.size, prefixLength, prefixOf(network, prefixLength))
            }

            private fun prefixOf(address: ByteArray, prefixLength: Int): BigInteger {
                return BigInteger(1, address).shiftRight(address.size * Byte.SIZE_BITS - prefixLength)
            }
        }
    }
}
