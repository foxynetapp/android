package net.foxynet.foxy.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import net.foxynet.foxy.Log
import net.foxynet.foxy.logged
import net.foxynet.foxy.engine.Engines
import uniffi.foxy.FoxyCore
import uniffi.foxy.wgRunner
import java.net.Inet6Address
import java.net.InetSocketAddress

/** One latency result: ms, or null when the server didn't answer; [method] as core names it; [engineFailed]: the probe's engine never came up. */
data class Latency(val ms: Long?, val method: String, val engineFailed: Boolean = false)

/** [Latency.method] when no method can measure the server (a TCP connect to a UDP-only protocol). */
const val NOT_MEASURABLE = "NotMeasurable"

/** How long a server gets before it reads "timeout" (the connected server, measured through the tunnel). */
private const val BUDGET_MS = 5000L

/** A probe's warm-up request (connect and handshakes included) and each of its two follow-ups. */
private const val WARM_MS = 5000
private const val FOLLOW_MS = 2000

private const val TAG = "latency"

/**
 * Latency tests, only on demand (the server sheet's test button, a row swipe, the ping tile, a connect): never
 * periodic, so nothing runs while the screen is off (battery). [ProbeRunner]'s I/O: core's probe plan, real delay
 * through the engines with protected sockets, TCP connect and ICMP on the physical network.
 */
class LatencyTester(private val ctx: Context, private val core: FoxyCore, private val url: () -> String) : ProbeIo {
    override fun plan(ids: List<Long>, realDelay: Boolean): List<ProbeGroup> = pinned { core.probePlan(ids, realDelay, it) }

    /** The last [pinned] answers: TCP, ICMP and AmneziaWG dial these too. */
    @Volatile private var ips: Map<String, List<String>> = emptyMap()

    /**
     * A probe plan whose hosts (and the test URL's) resolve as a connect resolves them, by Settings › Server address
     * lookup on the physical network: [plan] once with `{}` to learn the hosts, then again with their addresses.
     */
    fun pinned(plan: (String) -> String): List<ProbeGroup> {
        val hosts = parsePlan(plan("{}")).flatMap { g -> g.servers.flatMap { it.hosts + it.host } } + listOfNotNull(runCatching { java.net.URL(url()).host }.getOrNull())
        val found = ServerLookup.resolve(core, physical(), hosts).ips
        // merged: a retry or a draft test mustn't drop the answers a running group still dials
        synchronized(this) { ips = ips + found }
        return parsePlan(plan(Json.encodeToString(found)))
    }

    /** [host]'s pinned address, else the physical network's DNS. */
    private fun address(net: Network, host: String): java.net.InetAddress =
        ips[host]?.firstOrNull()?.let { java.net.InetAddress.getByName(it) } ?: net.getByName(host)

    override fun batch(group: ProbeGroup, concurrency: Int, label: String): ProbeBatch {
        val h = Engines.measureBatch(group.engine, group.config!!, group.servers.mapNotNull { it.tag }, url(), concurrency, WARM_MS, FOLLOW_MS, label)
        return object : ProbeBatch {
            override fun next(waitMs: Int) = Engines.measureNext(h, waitMs)?.let { Json.parseToJsonElement(it).jsonObject }
            override fun cancel() = Engines.measureCancel(h)
        }
    }

    override fun awg(t: ProbeTarget): Long {
        val wg = wgRunner(pinEndpoints(t.config!!))
        // a tunnel without DNS servers of its own still has to resolve the test URL's host through itself
        return Engines.awgMeasure(wg.uapi, wg.addresses, wg.dns.ifEmpty { listOf("1.1.1.1") }, wg.mtu.toInt(), url(), WARM_MS, FOLLOW_MS)
    }

    override fun direct(t: ProbeTarget): Long? = if (t.method == "Icmp") icmp(t.host, WARM_MS.toLong()) else tcp(t.host, t.port, WARM_MS.toLong())

    /** wg-quick `Endpoint` host names to addresses, resolved on the physical network (amneziawg-go takes addresses only). */
    private fun pinEndpoints(conf: String): String {
        val net = physical() ?: return conf
        val endpoint = Regex("""^(\s*Endpoint\s*=\s*)([^\s\[\]:]+):(\d+)\s*$""", RegexOption.IGNORE_CASE)
        return conf.lines().joinToString("\n") { line ->
            val m = endpoint.find(line) ?: return@joinToString line
            val (head, host, port) = m.destructured
            val all = ips[host]?.takeIf { it.isNotEmpty() }?.map { java.net.InetAddress.getByName(it) }
            val ip = runCatching { (all ?: net.getAllByName(host).toList()).let { a -> a.firstOrNull { it !is Inet6Address } ?: a.first() } }.getOrNull() ?: return@joinToString line
            head + (if (ip is Inet6Address) "[${ip.hostAddress}]" else ip.hostAddress) + ":" + port
        }
    }

    /**
     * While no session runs, the engines learn the physical network here: sing-box pauses its network without a
     * default interface ("missing default interface", and WireGuard probes then time out), and sockets bind to it.
     * The VPN service feeds both itself while it runs.
     */
    fun usePhysicalNetwork() {
        val n = physical() ?: return
        val lp = ctx.getSystemService(ConnectivityManager::class.java).getLinkProperties(n) ?: return
        val name = lp.interfaceName ?: return
        Engines.setUnderlyingNetwork(n.networkHandle)
        Engines.setDefaultInterface(name, if (Build.VERSION.SDK_INT >= 29 && lp.mtu > 0) lp.mtu else 1500, lp.linkAddresses.map { "${it.address.hostAddress}/${it.prefixLength}" })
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
            }.onFailure { Log.w(TAG, "${serverLabel(s)}: through the tunnel: ${it.message}") }.getOrNull()
        }, "RealDelay")
        Log.i(TAG, "${serverLabel(s)}: through the tunnel ${r.ms?.let { "$it ms" } ?: "timeout"}")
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
                val addr = address(net, host)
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
            val addr = address(net, host)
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


    private fun physical(): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        fun ok(n: Network) = cm.getNetworkCapabilities(n)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
        @Suppress("DEPRECATION")
        return cm.activeNetwork?.takeIf(::ok) ?: cm.allNetworks.firstOrNull(::ok)
    }
}

/** How the log names a server. */
fun serverLabel(s: Server) = "server ${s.id} \"${s.name}\" (${s.protocol})"
