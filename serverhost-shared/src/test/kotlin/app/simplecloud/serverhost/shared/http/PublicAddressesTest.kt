package app.simplecloud.serverhost.shared.http

import java.net.Inet6Address
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class PublicAddressesTest {

    @Test
    fun `blocks non-public IPv4 addresses`() {
        assertAll(
            false,
            "0.0.0.0",
            "0.255.255.255",
            "10.0.0.1",
            "10.255.255.255",
            "100.64.0.1",
            "100.127.255.255",
            "127.0.0.1",
            "127.255.255.254",
            "169.254.0.1",
            "169.254.169.254",
            "172.16.0.1",
            "172.31.255.255",
            "192.0.0.8",
            "192.0.2.1",
            "192.88.99.1",
            "192.168.0.1",
            "192.168.255.255",
            "198.18.0.1",
            "198.19.255.255",
            "198.51.100.1",
            "203.0.113.1",
            "224.0.0.1",
            "239.255.255.250",
            "240.0.0.1",
            "255.255.255.255",
        )
    }

    @Test
    fun `allows public IPv4 addresses`() {
        assertAll(
            true,
            "1.1.1.1",
            "8.8.8.8",
            "9.255.255.255",
            "11.0.0.0",
            "100.63.255.255",
            "100.128.0.0",
            "126.255.255.255",
            "128.0.0.0",
            "169.253.255.255",
            "169.255.0.0",
            "172.15.255.255",
            "172.32.0.0",
            "192.167.255.255",
            "192.169.0.0",
            "198.17.255.255",
            "198.20.0.0",
            "223.255.255.255",
        )
    }

    @Test
    fun `blocks non-public IPv6 addresses`() {
        assertAll(
            false,
            "::",
            "::1",
            "fe80::1",
            "febf:ffff::1",
            "fec0::1",
            "fc00::1",
            "fd12:3456:789a::1",
            "ff02::1",
            "100::1",
            "64:ff9b:1::1",
            "2001::1",
            "2001:2::1",
            "2001:10::1",
            "2001:1ff:ffff:ffff::1",
            "2001:db8::1",
            "3fff::1",
            "3fff:fff:ffff::1",
            "4000::1",
        )
    }

    @Test
    fun `allows public IPv6 addresses`() {
        assertAll(
            true,
            "2606:4700:4700::1111",
            "2001:4860:4860::8888",
            "2a00:1450:4001::1",
            "2001:200::1",
            "2001:dc0::1",
            "3ffe:ffff::1",
            "3fff:1000::1",
        )
    }

    @Test
    fun `judges IPv6 forms with an embedded IPv4 address by that address`() {
        assertAll(
            false,
            "::127.0.0.1",
            "64:ff9b::a9fe:a9fe",
            "64:ff9b::10.0.0.1",
            "2002:7f00:1::1",
            "2002:a9fe:a9fe::1",
        )
        assertAll(true, "64:ff9b::808:808", "2002:808:808::1")
    }

    @Test
    fun `judges IPv4-mapped IPv6 addresses by the IPv4 address`() {
        // InetAddress turns "::ffff:a.b.c.d" literals into IPv4 addresses, so build the IPv6 form explicitly too.
        for ((ipv4, expected) in listOf("127.0.0.1" to false, "169.254.169.254" to false, "8.8.8.8" to true)) {
            val mapped = ByteArray(10) + byteArrayOf(-1, -1) + InetAddress.getByName(ipv4).address
            assertEquals(expected, PublicAddresses.isPublic(Inet6Address.getByAddress(null, mapped, -1)), ipv4)
            assertEquals(expected, PublicAddresses.isPublic(InetAddress.getByName("::ffff:$ipv4")), ipv4)
        }
    }

    private fun assertAll(expected: Boolean, vararg addresses: String) {
        for (address in addresses) {
            assertEquals(expected, PublicAddresses.isPublic(InetAddress.getByName(address)), address)
        }
    }
}
