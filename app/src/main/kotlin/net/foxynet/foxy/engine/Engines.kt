package net.foxynet.foxy.engine

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import net.foxynet.foxy.Log

/** `libfoxyengines.so` (engines/go): Xray-core, sing-box, amneziawg-go. */
@Suppress("FunctionName")
internal interface EngineLib : Library {
    fun engine_start(kind: Int, cfg: ByteArray, n: Int): Long
    fun engine_stop(handle: Long): Int
    fun engine_last_error(): Pointer
    fun engine_free(p: Pointer)
    fun engine_set_host(protect: ProtectFn, openTun: OpenTunFn)
    fun engine_set_default_interface(name: String, mtu: Int, addrs: String)
    fun engine_crash_to(path: String)
    fun engine_set_asset_dir(path: String)
    fun engine_set_xray_tun_fd(fd: Int)
    fun engine_l3_bridge_start(addrs: String, dns: String, mtu: Int, port: Int, user: String, pass: String): Long
    fun engine_l3_bridge_fd(handle: Long): Int
    fun engine_awg_bridge_start(uapi: ByteArray, n: Int, addrs: String, dns: String, mtu: Int, port: Int, user: String, pass: String): Long
    fun engine_measure(kind: Int, cfg: ByteArray, n: Int, url: String, timeoutMs: Int, label: String): Long
    fun engine_probe(handle: Long, tag: String, url: String, timeoutMs: Int): Long
    fun engine_measure_batch(kind: Int, cfg: ByteArray, n: Int, tags: String, url: String, concurrency: Int, warmMs: Int, followMs: Int, label: String): Long
    fun engine_measure_next(handle: Long, waitMs: Int): Pointer
    fun engine_measure_cancel(handle: Long)
    fun engine_awg_measure(uapi: ByteArray, n: Int, addrs: String, dns: String, mtu: Int, url: String, warmMs: Int, followMs: Int): Long
    fun engine_awg_handshaken(handle: Long): Int
    fun engine_awg_start_fd(fd: Int, uapi: ByteArray, n: Int): Long
    fun engine_awg_socket(handle: Long, v6: Int): Int
    fun engine_sstp_start(profile: String, addr: String): Long
    fun engine_l2tp_start(fd: Int, profile: String): Long
    fun engine_ppp_wait(handle: Long): Pointer?
    fun engine_dump_goroutines()
    fun engine_set_underlying_network(handle: Long)
}

/** `VpnService.protect(fd)`: 1 = protected. */
fun interface ProtectFn : Callback { fun invoke(fd: Int): Int }

/** Builds the VPN interface from sing-box's TUN options (JSON) and returns its detached fd, or -1. */
fun interface OpenTunFn : Callback { fun invoke(optionsJson: String): Int }

class EngineException(message: String) : Exception(message)

object Engines {
    const val XRAY = 1
    const val SING_BOX = 2

    /** Where a fatal Go error goes (Log.goCrashFile), set before the library loads: loading it at app start costs memory. */
    @Volatile var crashFile: String? = null

    private val lib: EngineLib by lazy { Native.load("foxyengines", EngineLib::class.java).also { l -> crashFile?.let { l.engine_crash_to(it) } } }

    // JNA callbacks must stay strongly reachable while Go may call them.
    private var host: Pair<ProtectFn, OpenTunFn>? = null

    @Synchronized fun setHost(protect: ProtectFn, openTun: OpenTunFn) {
        host = protect to openTun
        lib.engine_set_host(protect, openTun)
    }

    /** Where Xray finds `<sha256>.dat` geo files (XRAY_LOCATION_ASSET). */
    fun setAssetDir(path: String) = lib.engine_set_asset_dir(path)

    /** The underlying network's interface ("" = none), its MTU and prefixes ("a/len"). */
    /** Drops the host (the service and its tunnel are gone): protect has nothing to do, no tun can open. */
    @Synchronized fun clearHost() {
        val closed = ProtectFn { 1 } to OpenTunFn { -1 }
        lib.engine_set_host(closed.first, closed.second)
        host = closed
    }

    /** The underlying network's handle (0 = none): engines bind their own sockets to it, outside the tunnel. */
    fun setUnderlyingNetwork(handle: Long) = lib.engine_set_underlying_network(handle)

    fun setDefaultInterface(name: String, mtu: Int, addrs: List<String>) =
        lib.engine_set_default_interface(name, mtu, addrs.joinToString(","))

    /** Starts an engine; returns its handle. */
    fun start(kind: Int, config: String): Long {
        val bytes = config.toByteArray()
        val h = lib.engine_start(kind, bytes, bytes.size)
        if (h < 0) throw EngineException(lastError())
        return h
    }

    /**
     * Real delay through an outbound-only engine config (`Probe` from core): the fastest of up to two follow-up
     * GETs to [url] after a warm-up, in ms. Its sockets are protected, so it measures outside the tunnel. [label]
     * names the server in the engine's log lines (sing-box; Xray has one log for the whole process).
     */
    fun measure(engine: String, config: String, url: String, timeoutMs: Int = 8000, label: String = "probe"): Long {
        val kind = if (engine == "SingBox") SING_BOX else XRAY
        val bytes = config.toByteArray()
        val ms = lib.engine_measure(kind, bytes, bytes.size, url, timeoutMs, label)
        if (ms < 0) throw EngineException(lastError())
        return ms
    }

    /**
     * Probes every outbound [tags] of an outbound-only config (a `probe_plan` group) through one instance,
     * [concurrency] at a time, in the background; read its events with [measureNext], stop it with [measureCancel].
     * [warmMs] bounds each warm-up request, [followMs] each of two follow-ups. Returns the batch's handle.
     */
    fun measureBatch(engine: String, config: String, tags: List<String>, url: String, concurrency: Int, warmMs: Int, followMs: Int, label: String): Long {
        val bytes = config.toByteArray()
        return lib.engine_measure_batch(if (engine == "SingBox") SING_BOX else XRAY, bytes, bytes.size, tags.joinToString(","), url, concurrency, warmMs, followMs, label)
    }

    /** The batch's next event (a JSON object), waiting up to [waitMs]; null when none came. */
    fun measureNext(handle: Long, waitMs: Int): String? {
        val p = lib.engine_measure_next(handle, waitMs)
        return try { p.getString(0).ifEmpty { null } } finally { lib.engine_free(p) }
    }

    fun measureCancel(handle: Long) = lib.engine_measure_cancel(handle)

    /** Real delay through an AmneziaWG / WireGuard server on a userspace netstack (no VPN interface), in ms. */
    fun awgMeasure(uapi: String, addrs: List<String>, dns: List<String>, mtu: Int, url: String, warmMs: Int, followMs: Int): Long {
        val bytes = uapi.toByteArray()
        val ms = lib.engine_awg_measure(bytes, bytes.size, addrs.joinToString(","), dns.joinToString(","), mtu, url, warmMs, followMs)
        if (ms < 0) throw EngineException(lastError())
        return ms
    }

    /**
     * One GET to [url] through a running instance's exit (sing-box: the outbound or endpoint [tag]; Xray: its first
     * outbound): true when it answered. Tells a tunnel that carries traffic from one that only started.
     */
    fun probe(handle: Long, tag: String, url: String, timeoutMs: Int = 4000): Boolean =
        lib.engine_probe(handle, tag, url, timeoutMs).let { if (it < 0) Log.w("engine", "probe through $tag: ${lastError()}"); it > 0 }

    /** Every WireGuard / AmneziaWG peer has completed a handshake. */
    fun awgHandshaken(handle: Long): Boolean = lib.engine_awg_handshaken(handle) == 1

    /** WireGuard / AmneziaWG on a VPN TUN fd (ownership passes to the engine) with UAPI text; returns a handle. */
    fun awgStartFd(fd: Int, uapi: String): Long {
        val bytes = uapi.toByteArray()
        val h = lib.engine_awg_start_fd(fd, bytes, bytes.size)
        if (h < 0) throw EngineException(lastError())
        return h
    }

    /** The fd of a WireGuard / AmneziaWG instance's UDP socket (IPv4 or IPv6), for VpnService.protect; -1 = none. */
    fun awgSocket(handle: Long, v6: Int): Int = lib.engine_awg_socket(handle, v6)

    /** SSTP (Foxy's own client in the engine library): blocks until IP flows (<= 30 s); returns a handle. */
    fun sstpStart(profileJson: String, addr: String): Long {
        val h = lib.engine_sstp_start(profileJson, addr)
        if (h < 0) throw EngineException(lastError())
        return h
    }

    /** L2TP + PPP over libfoxyike's socketpair end [fd] (ownership passes); blocks until IP flows. */
    fun l2tpStart(fd: Int, profileJson: String): Long {
        val h = lib.engine_l2tp_start(fd, profileJson)
        if (h < 0) throw EngineException(lastError())
        return h
    }

    /** Blocks until the PPP tunnel [handle] ends; returns why, or null when it was stopped on purpose. */
    fun pppWait(handle: Long): String? = lib.engine_ppp_wait(handle)?.let { p -> try { p.getString(0) } finally { lib.engine_free(p) } }

    /** The bridge's SOCKS5 account (core's `Slots.l3_bridge`). */
    data class Bridge(val port: Int, val user: String, val pass: String)

    /**
     * Routed L3: a netstack with the tunnel's addresses and a password SOCKS5 server on
     * 127.0.0.1:[b].port that sing-box's "tunnel" exit dials. Returns (handle, the packet engine's tun fd).
     */
    fun l3Bridge(addrs: List<String>, dns: List<String>, mtu: Int, b: Bridge): Pair<Long, Int> {
        val h = lib.engine_l3_bridge_start(addrs.joinToString(","), dns.joinToString(","), mtu, b.port, b.user, b.pass)
        if (h < 0) throw EngineException(lastError())
        return h to lib.engine_l3_bridge_fd(h)
    }

    /** AmneziaWG / WireGuard on the bridge's netstack (routed L3): no VPN interface of its own. */
    fun awgBridge(uapi: String, addrs: List<String>, dns: List<String>, mtu: Int, b: Bridge): Long {
        val bytes = uapi.toByteArray()
        val h = lib.engine_awg_bridge_start(bytes, bytes.size, addrs.joinToString(","), dns.joinToString(","), mtu, b.port, b.user, b.pass)
        if (h < 0) throw EngineException(lastError())
        return h
    }

    /** The VPN interface fd for Xray's own TUN inbound (Xray reads `xray.tun.fd`); ownership passes to Xray. */
    fun setXrayTunFd(fd: Int) = lib.engine_set_xray_tun_fd(fd)

    /** Every goroutine's stack into the engine log (diagnosing a VPN interface that outlived its engine). */
    fun dumpGoroutines() = lib.engine_dump_goroutines()

    fun stop(handle: Long) {
        if (lib.engine_stop(handle) != 0) throw EngineException(lastError())
    }

    private fun lastError(): String {
        val p = lib.engine_last_error()
        return try { p.getString(0) } finally { lib.engine_free(p) }
    }
}
