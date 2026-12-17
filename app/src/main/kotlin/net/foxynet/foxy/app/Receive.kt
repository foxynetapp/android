package net.foxynet.foxy.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import uniffi.foxy.ShareReceiver
import uniffi.foxy.ShareSend
import uniffi.foxy.shareAnsweredPort
import uniffi.foxy.shareDiscoveryPort
import uniffi.foxy.shareMaxResponders
import uniffi.foxy.shareProbe
import uniffi.foxy.shareRequestComplete
import java.nio.ByteBuffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom

private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }

/** Reads until core says the request or response is whole (or too big to take). */
private fun InputStream.readMessage(): ByteArray {
    val buf = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (!shareRequestComplete(buf.toByteArray())) {
        val n = read(chunk)
        if (n < 0) break
        buf.write(chunk, 0, n)
    }
    return buf.toByteArray()
}

/**
 * The Wi-Fi or Ethernet network, so LAN sockets don't go into Foxy's own tunnel while it's connected (the app
 * is inside its VPN unless excluded).
 */
private fun lanNetwork(ctx: Context): Network? {
    val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
    return cm.allNetworks.firstOrNull { n ->
        cm.getNetworkCapabilities(n)?.let {
            (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } == true
    }
}

/** Site-local IPv4 addresses (with their broadcast) of up, non-tunnel interfaces, Wi-Fi-like ones first. */
private fun lanAddresses() = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
    .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.name.startsWith("tun") }
    .sortedBy { n -> if (listOf("wlan", "swlan", "ap", "eth").any { n.name.startsWith(it) }) 0 else 1 } // mobile data (rmnet) last
    .flatMap { it.interfaceAddresses }
    .filter { it.address is Inet4Address && it.address.isSiteLocalAddress }

/**
 * This device's LAN address and its broadcast: the Wi-Fi or Ethernet network's own (the one UDP uses), else a scan
 * (no such network: this phone is the hotspot).
 */
private fun lanAddress(ctx: Context): Pair<InetAddress, InetAddress?>? {
    val la = lanNetwork(ctx)?.let { ctx.getSystemService(ConnectivityManager::class.java)?.getLinkProperties(it) }
        ?.linkAddresses?.firstOrNull { it.address is Inet4Address }
    if (la != null) {
        val mask = if (la.prefixLength == 0) 0 else -1 shl (32 - la.prefixLength)
        val bcast = ByteBuffer.wrap(la.address.address).int or mask.inv()
        return la.address to InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(bcast).array())
    }
    return lanAddresses().firstOrNull()?.let { it.address to it.broadcast }
}

/** How one send went, best first. */
enum class SendOutcome {
    Sent,
    /** The text went out but its confirmation didn't come back: it may have arrived. */
    Unconfirmed,
    /** A device answered but doesn't show that code (or it expired). */
    WrongCode,
    /** Couldn't connect, or the device went away before the text was sent. */
    Unreachable,
    /** No device answered the search. */
    NoDevice,
}

/**
 * "Receive from another device" (core `share::receive`): a LAN-only HTTP server plus a UDP discovery listener
 * that live while the Receive sheet is open. Core decides everything (code, limits, crypto); this only moves
 * bytes. The text it returns is untrusted: the caller hands it to the Add flow's preview.
 *
 * @throws IOException when the device has no LAN address (no Wi-Fi or Ethernet).
 */
class ReceiveServer(ctx: Context) : AutoCloseable {
    private val receiver = ShareReceiver(random(8), System.currentTimeMillis())
    private val address: InetAddress = lanAddress(ctx)?.first ?: throw IOException("no LAN address")
    // bound to the LAN address only, never 0.0.0.0
    private val server = ServerSocket(0, 8, address)
    // discovery binds the wildcard address (a socket bound to one address gets no broadcasts); core answers LAN
    // peers only. Null when the port is taken: the QR still works, typing doesn't.
    private val udp: DatagramSocket? = runCatching {
        DatagramSocket(null).apply {
            reuseAddress = true
            lanNetwork(ctx)?.bindSocket(this)
            bind(InetSocketAddress(shareDiscoveryPort().toInt()))
        }
    }.getOrNull()
    // many Wi-Fi drivers drop broadcasts (discovery probes) without it; held while the sheet is open
    private val multicast = ctx.applicationContext.getSystemService(WifiManager::class.java)?.createMulticastLock("foxy-rx")
        ?.apply { setReferenceCounted(false); runCatching { acquire() } }

    /** The QR code's text. */
    val qr: String = receiver.qr(address.hostAddress!!.substringBefore('%'), server.localPort.toUShort())
    /** The code under the QR, "4821 0937". */
    val shown: String = receiver.shown()
    val expiresMs: Long get() = receiver.expiresMs()

    /** Blocks (IO thread) until text arrives; null when the code died or [close] was called. */
    fun await(): String? {
        udp?.let { u ->
            Thread({
                val buf = ByteArray(64)
                while (!u.isClosed) {
                    val p = DatagramPacket(buf, buf.size)
                    try { u.receive(p) } catch (_: IOException) { break }
                    val a = receiver.answer(p.data.copyOf(p.length), p.address.hostAddress.orEmpty(), server.localPort.toUShort(), System.currentTimeMillis())
                    if (a != null) runCatching { u.send(DatagramPacket(a, a.size, p.socketAddress)) }
                }
            }, "foxy-rx-discovery").apply { isDaemon = true }.start()
        }
        while (!server.isClosed) {
            val c = try { server.accept() } catch (_: IOException) { return null }
            // Limitation: one connection at a time with a 5 s read timeout; a slow LAN client delays others by 5 s
            val reply = c.use {
                try {
                    c.soTimeout = 5_000
                    receiver.handle(c.getInputStream().readMessage(), c.inetAddress.hostAddress.orEmpty(), System.currentTimeMillis(), random(64))
                        .also { c.getOutputStream().write(it.response); c.getOutputStream().flush() }
                } catch (_: IOException) { null }
            } ?: continue
            if (reply.received != null || reply.closed) { close(); return reply.received }
        }
        return null
    }

    override fun close() {
        runCatching { server.close() }
        runCatching { udp?.close() }
        runCatching { multicast?.release() }
    }
}

/** "Send to a device": finds receivers on the LAN and runs core's exchange with them. Call on an IO thread. */
class Sender(private val ctx: Context) {
    /** Receivers that answered a broadcast probe, one per address. */
    fun discover(): List<InetSocketAddress> = runCatching {
        DatagramSocket(null).use { u ->
            u.reuseAddress = true
            lanNetwork(ctx)?.bindSocket(u)
            u.bind(InetSocketAddress(0))
            u.broadcast = true
            u.soTimeout = 250
            val port = shareDiscoveryPort().toInt()
            val probe = shareProbe()
            val to = listOfNotNull(InetAddress.getByName("255.255.255.255"), lanAddress(ctx)?.second).distinct()
            val found = LinkedHashMap<InetAddress, InetSocketAddress>()
            val buf = ByteArray(64)
            val until = System.currentTimeMillis() + 1_500
            var nextProbe = 0L
            while (System.currentTimeMillis() < until) {
                if (System.currentTimeMillis() >= nextProbe) {
                    to.forEach { runCatching { u.send(DatagramPacket(probe, probe.size, it, port)) } }
                    nextProbe = System.currentTimeMillis() + 500
                }
                val p = DatagramPacket(buf, buf.size)
                try { u.receive(p) } catch (_: SocketTimeoutException) { continue }
                val tcp = shareAnsweredPort(p.data.copyOf(p.length)) ?: continue
                if (p.address.isSiteLocalAddress || p.address.isLinkLocalAddress) found.putIfAbsent(p.address, InetSocketAddress(p.address, tcp.toInt()))
            }
            found.values.toList()
        }
    }.getOrDefault(emptyList())

    /** A typed code: tries the receivers found until one that knows the code takes [text]; else the best outcome. */
    fun sendTyped(code: String, text: String): SendOutcome {
        var best = SendOutcome.NoDevice
        for (a in discover().take(shareMaxResponders().toInt())) {
            val o = sendTo(a, code, text)
            if (o == SendOutcome.Sent) return o
            if (o < best) best = o
        }
        return best
    }

    /** One exchange with one receiver (also the scanned-QR path, with the QR's address and code). */
    fun sendTo(addr: InetSocketAddress, code: String, text: String): SendOutcome = runCatching {
        ShareSend(code, random(64)).use { s ->
            val first = exchange(addr, s.first()) ?: return SendOutcome.Unreachable
            val second = s.seal(first, text) ?: return SendOutcome.WrongCode
            // the text went out once the request is written: a lost reply is "may have arrived", not a failure
            val reply = try { exchange(addr, second) } catch (_: IOException) { return SendOutcome.Unreachable } ?: return SendOutcome.Unconfirmed
            if (s.done(reply)) SendOutcome.Sent else SendOutcome.WrongCode
        }
    }.getOrDefault(SendOutcome.Unreachable)

    /**
     * A plain socket: Android's cleartext policy covers HTTP clients, and the payload is sealed anyway. Throws when
     * it can't connect or write; null when the reply doesn't come back whole.
     */
    private fun exchange(addr: InetSocketAddress, request: ByteArray): ByteArray? = Socket().use { s ->
        lanNetwork(ctx)?.bindSocket(s)
        s.connect(addr, 3_000)
        s.soTimeout = 5_000
        s.getOutputStream().write(request)
        s.getOutputStream().flush()
        runCatching { s.getInputStream().readMessage() }.getOrNull()?.takeIf { shareRequestComplete(it) }
    }
}
