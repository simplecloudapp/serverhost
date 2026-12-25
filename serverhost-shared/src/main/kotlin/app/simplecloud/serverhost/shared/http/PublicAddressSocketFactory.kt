package app.simplecloud.serverhost.shared.http

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/**
 * Creates sockets that refuse to connect to non-public addresses.
 *
 * The check runs on the address the socket is about to connect to, after DNS resolution. It therefore covers
 * literal IP hosts, every address a host resolves to, every redirect hop and DNS rebinding, without a separate
 * lookup that could disagree with the one used for the connection.
 */
internal class PublicAddressSocketFactory : SocketFactory() {

    override fun createSocket(): Socket = PublicAddressSocket()

    override fun createSocket(host: String, port: Int): Socket {
        return connect(InetSocketAddress(host, port), null)
    }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket {
        return connect(InetSocketAddress(host, port), InetSocketAddress(localHost, localPort))
    }

    override fun createSocket(host: InetAddress, port: Int): Socket {
        return connect(InetSocketAddress(host, port), null)
    }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket {
        return connect(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))
    }

    private fun connect(endpoint: InetSocketAddress, localEndpoint: InetSocketAddress?): Socket {
        val socket = PublicAddressSocket()
        try {
            if (localEndpoint != null) {
                socket.bind(localEndpoint)
            }
            socket.connect(endpoint)
        } catch (exception: IOException) {
            socket.close()
            throw exception
        }
        return socket
    }

    private class PublicAddressSocket : Socket() {

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val address = (endpoint as? InetSocketAddress)?.address
            if (address == null || !PublicAddresses.isPublic(address)) {
                throw HttpTransferException("Refusing to connect to $endpoint: not a public address")
            }
            super.connect(endpoint, timeout)
        }
    }
}
