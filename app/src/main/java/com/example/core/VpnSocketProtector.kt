package com.example.core

import okhttp3.OkHttpClient
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.SocketException
import javax.net.SocketFactory

/**
 * Process-scoped Android VpnService.protect() bridge.
 * Registered by VortexVpnService in onCreate() and cleared in onDestroy().
 *
 * Every outbound socket created by the primary tunnel, WireGuard/Amnezia/MASQUE/QUIC probes,
 * EndpointScanner, StunProber, Psiphon chain, DNS/DoH lookups, and OkHttp clients MUST pass
 * through this protector to prevent infinite routing loops inside Android's VpnService.
 */
object VpnSocketProtector {

    @Volatile
    private var socketProtector: ((Socket) -> Boolean)? = null

    @Volatile
    private var datagramProtector: ((DatagramSocket) -> Boolean)? = null

    @Volatile
    private var fdProtector: ((Int) -> Boolean)? = null

    fun register(
        onProtectSocket: (Socket) -> Boolean,
        onProtectDatagram: (DatagramSocket) -> Boolean,
        onProtectFd: (Int) -> Boolean
    ) {
        socketProtector = onProtectSocket
        datagramProtector = onProtectDatagram
        fdProtector = onProtectFd
    }

    fun clear() {
        socketProtector = null
        datagramProtector = null
        fdProtector = null
    }

    fun isActive(): Boolean = socketProtector != null

    /**
     * Protects a TCP/TLS Socket from being routed back into the active VpnService TUN interface.
     * Returns true if protected or if no VPN service is currently active.
     */
    fun protect(socket: Socket): Boolean {
        val protector = socketProtector ?: return true
        return runCatching { protector(socket) }.getOrDefault(false)
    }

    /**
     * Protects a UDP DatagramSocket (STUN, QUIC, WireGuard, AmneziaWG) from VPN routing loops.
     * Returns true if protected or if no VPN service is currently active.
     */
    fun protect(socket: DatagramSocket): Boolean {
        val protector = datagramProtector ?: return true
        return runCatching { protector(socket) }.getOrDefault(false)
    }

    /**
     * Protects a raw OS file descriptor (for native sing-box / tun2socks / wg-go / Psiphon cores).
     */
    fun protectFd(fd: Int): Boolean {
        val protector = fdProtector ?: return true
        return runCatching { protector(fd) }.getOrDefault(false)
    }

    /**
     * Creates a new unbound TCP Socket already protected from VPN routing loops.
     */
    fun createProtectedSocket(): Socket {
        return Socket().also { protect(it) }
    }

    /**
     * Creates a new UDP DatagramSocket already protected from VPN routing loops.
     */
    @Throws(SocketException::class)
    fun createProtectedDatagramSocket(): DatagramSocket {
        return DatagramSocket().also { protect(it) }
    }

    /**
     * SocketFactory for OkHttpClient that protects every newly allocated outbound Socket
     * immediately before TCP connect().
     */
    val okHttpSocketFactory: SocketFactory = object : SocketFactory() {
        private val delegate = SocketFactory.getDefault()

        override fun createSocket(): Socket {
            return Socket().also { protect(it) }
        }

        @Throws(IOException::class)
        override fun createSocket(host: String, port: Int): Socket {
            return delegate.createSocket(host, port).also { protect(it) }
        }

        @Throws(IOException::class)
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket {
            return delegate.createSocket(host, port, localHost, localPort).also { protect(it) }
        }

        @Throws(IOException::class)
        override fun createSocket(host: InetAddress, port: Int): Socket {
            return delegate.createSocket(host, port).also { protect(it) }
        }

        @Throws(IOException::class)
        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket {
            return delegate.createSocket(address, port, localAddress, localPort).also { protect(it) }
        }
    }

    fun OkHttpClient.Builder.withVpnProtection(): OkHttpClient.Builder =
        this.socketFactory(okHttpSocketFactory)
}
