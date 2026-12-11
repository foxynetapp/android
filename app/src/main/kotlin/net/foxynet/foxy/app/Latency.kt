package net.foxynet.foxy.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.foxynet.foxy.Log
import net.foxynet.foxy.logged
import net.foxynet.foxy.engine.Engines
import uniffi.foxy.FoxyCore
import java.net.Inet6Address
import java.net.InetSocketAddress

/** One latency result: ms, or null when the server didn't answer; [method] as core names it. */
data class Latency(val ms: Long?, val method: String)

/** [Latency.method] when no method can measure the server (a TCP connect to a UDP-only protocol). */
const val NOT_MEASURABLE = "NotMeasurable"

/** Protocols that only speak UDP: a TCP connect can't reach them. */
private val UDP_ONLY = setOf("wireguard", "amneziawg", "hysteria", "hysteria2", "tuic")

/** System VPNs on UDP (IKE, L2TP): no proxy to send a request through and no TCP port, so ICMP. */
private val ICMP_ONLY = setOf("ikev2", "l2tp")

/** How long a server gets before it reads "timeout"; quick failures are retried within it. */
private const val BUDGET_MS = 5000L

private const val TAG = "latency"

/**
 * Latency tests, only on demand (the server sheet's test button, a connect): never periodic, so nothing runs
 * while the screen is off (battery). Real delay (an HTTP request through the server, via the engine with
 * protected sockets) where core can build a probe; ICMP for the UDP system VPNs; else a TCP connect, both on the
 * physical network. Four at a time.
 */
class LatencyTester(private val ctx: Context, private val core: FoxyCore, private val url: () -> String) {
    private val limit = Semaphore(4)

    /** [method] is core's `LatencyMethod`: `TcpConnect` skips the engine; `Icmp` runs as real delay except where ICMP is the only way. */
    suspend fun measure(s: Server, method: String): Latency = withContext(Dispatchers.IO) { limit.withPermit { one(s, method) } }

    private fun one(s: Server, method: String): Latency {
        val now = System.currentTimeMillis() / 1000
        val proto = s.protocol.lowercase()
        val who = label(s)
        val probe = if (method == "TcpConnect" || proto in ICMP_ONLY) null
            else runCatching { core.probeConfig(s.id) }.onFailure { Log.i(TAG, "$who: no probe: ${it.message}") }.getOrNull()
        val (m, attempt) = when {
            proto in ICMP_ONLY -> "Icmp" to { left: Long -> icmp(s.host, left) }
            probe != null -> "RealDelay" to { left: Long ->
                // the reason goes to the log: a failed probe otherwise just reads "timeout"
                runCatching { Engines.measure(probe.engine, probe.config, url(), left.toInt(), who) }
                    .onFailure { Log.w(TAG, "$who: ${probe.engine} probe failed: ${it.message}") }.getOrNull()
            }
            // nothing listens on TCP there: a connect would always read "timeout" (shown as "n/a", not stored)
            proto in UDP_ONLY -> return Latency(null, NOT_MEASURABLE).also { Log.i(TAG, "$who: not measurable over TCP") }
            else -> "TcpConnect" to { left: Long -> tcp(s.host, s.port, left) }
        }
        Log.i(TAG, "$who: $m")
        val r = Latency(withinBudget(attempt), m)
        Log.i(TAG, "$who: $m ${r.ms?.let { "$it ms" } ?: "timeout"}")
        runCatching { core.reportLatency(s.id, r.method, r.ms?.toUInt(), now) }.logged(TAG, "report")
        return r
    }

    /**
     * Real delay of the connected server, for any protocol (L2TP and SSTP included): GETs to the test URL over the
     * default network, which is the tunnel while connected (Foxy is inside its own VPN). A warm-up, then the
     * fastest of two follow-ups on the kept-alive connection, as the engines measure.
     */
    suspend fun throughTunnel(s: Server): Latency = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis() / 1000
        val r = Latency(withinBudget { left ->
            runCatching {
                fun get(): Long {
                    val c = java.net.URL(url()).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = left.toInt(); c.readTimeout = left.toInt(); c.instanceFollowRedirects = false
                    val t = System.nanoTime()
                    c.inputStream.use { it.readBytes() } // drained: the connection goes back to the pool
                    return (System.nanoTime() - t) / 1_000_000
                }
                val warm = get()
                listOfNotNull(runCatching { get() }.getOrNull(), runCatching { get() }.getOrNull()).minOrNull() ?: warm
            }.onFailure { Log.w(TAG, "${label(s)}: through the tunnel: ${it.message}") }.getOrNull()
        }, "RealDelay")
        Log.i(TAG, "${label(s)}: through the tunnel ${r.ms?.let { "$it ms" } ?: "timeout"}")
        runCatching { core.reportLatency(s.id, r.method, r.ms?.toUInt(), now) }.logged(TAG, "report")
        r
    }

    /** Tries until one answer or [BUDGET_MS] is spent, so a quick failure doesn't flash "timeout" at once. */
    private fun withinBudget(attempt: (Long) -> Long?): Long? {
        val end = SystemClock.elapsedRealtime() + BUDGET_MS
        while (true) {
            val left = end - SystemClock.elapsedRealtime()
            if (left < 200) return null
            attempt(left)?.let { return it }
            Thread.sleep(minOf(300L, maxOf(0L, end - SystemClock.elapsedRealtime())))
        }
    }

    /** A TCP connect outside the tunnel (the best non-VPN network), so a running VPN doesn't skew it. */
    private fun tcp(host: String, port: Int, timeoutMs: Long): Long? {
        if (host.isEmpty() || port == 0) return null
        val net = physical() ?: return null
        return runCatching {
            net.socketFactory.createSocket().use { sock ->
                val addr = net.getByName(host)
                val t = System.nanoTime()
                sock.connect(InetSocketAddress(addr, port), timeoutMs.toInt())
                (System.nanoTime() - t) / 1_000_000
            }
        }.onFailure { Log.w(TAG, "tcp $host:$port: $it") }.getOrNull()
    }

    /** One echo over an unprivileged ping socket bound to the physical network; the kernel fills in id and checksum. */
    private fun icmp(host: String, timeoutMs: Long): Long? {
        if (host.isEmpty()) return null
        val net = physical() ?: return null
        return runCatching {
            val addr = net.getByName(host)
            val v6 = addr is Inet6Address
            val fd = Os.socket(if (v6) OsConstants.AF_INET6 else OsConstants.AF_INET, OsConstants.SOCK_DGRAM, if (v6) OsConstants.IPPROTO_ICMPV6 else OsConstants.IPPROTO_ICMP)
            try {
                net.bindSocket(fd)
                val req = byteArrayOf(if (v6) 128.toByte() else 8, 0, 0, 0, 0, 0, 0, 1)
                val t = System.nanoTime()
                Os.sendto(fd, req, 0, req.size, 0, addr, 0)
                val buf = ByteArray(128)
                val reply: Byte = if (v6) 129.toByte() else 0
                val pfd = StructPollfd().apply { this.fd = fd; events = OsConstants.POLLIN.toShort() }
                while (true) {
                    val left = timeoutMs - (System.nanoTime() - t) / 1_000_000
                    if (left <= 0 || Os.poll(arrayOf(pfd), left.toInt()) <= 0) return@runCatching null
                    val n = Os.recvfrom(fd, buf, 0, buf.size, 0, null)
                    if (n > 0 && buf[0] == reply) return@runCatching (System.nanoTime() - t) / 1_000_000
                }
                @Suppress("UNREACHABLE_CODE") null
            } finally { Os.close(fd) }
        }.onFailure { Log.w(TAG, "icmp $host: ${it.message}") }.getOrNull()
    }

    private fun label(s: Server) = "server ${s.id} \"${s.name}\" (${s.protocol})"

    private fun physical(): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        fun ok(n: Network) = cm.getNetworkCapabilities(n)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
        @Suppress("DEPRECATION")
        return cm.activeNetwork?.takeIf(::ok) ?: cm.allNetworks.firstOrNull(::ok)
    }
}
