package io.nekohasekai.sagernet.utils

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import javax.net.SocketFactory

/**
 * Only the IP probe's HTTP proxy connection uses this loopback source. Other
 * clients of the shared mixed listener must still follow the user's rules.
 * This is a routing hint, not an authentication mechanism.
 */
internal object LandingProbeSocketFactory : SocketFactory() {
    const val SOURCE = "127.0.0.2"
    private val local = InetAddress.getByName(SOURCE)

    override fun createSocket(): Socket {
        val socket = Socket(Proxy.NO_PROXY)
        try {
            socket.bind(InetSocketAddress(local, 0))
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    override fun createSocket(host: String, port: Int) = Socket(host, port, local, 0)
    override fun createSocket(host: InetAddress, port: Int) = Socket(host, port, local, 0)
    override fun createSocket(host: String, port: Int, address: InetAddress?, localPort: Int) =
        Socket(host, port, address ?: local, localPort)
    override fun createSocket(host: InetAddress, port: Int, address: InetAddress?, localPort: Int) =
        Socket(host, port, address ?: local, localPort)
}
