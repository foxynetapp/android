package net.foxynet.foxy.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import net.foxynet.foxy.Log
import net.foxynet.foxy.logged
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.foxynet.foxy.app.ServerLookup
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import net.foxynet.foxy.BuildConfig
import net.foxynet.foxy.FoxyApp
import net.foxynet.foxy.MainActivity
import net.foxynet.foxy.R
import net.foxynet.foxy.engine.EngineException
import net.foxynet.foxy.engine.Engines
import net.foxynet.foxy.engine.Ike
import net.foxynet.foxy.engine.IkeOpenTun
import net.foxynet.foxy.engine.IkeProtect
import net.foxynet.foxy.engine.IkeStatus
import net.foxynet.foxy.ui.AlwaysOn
import net.foxynet.foxy.ui.PerApp
import net.foxynet.foxy.engine.OpenTunFn
import net.foxynet.foxy.engine.ProtectFn
import uniffi.foxy.FoxySession
import uniffi.foxy.planHosts
import uniffi.foxy.wgRunner
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom

/**
 * Foxy's VpnService: runs core's session state machine and the engines in-process (one process).
 * Started with [ACTION_CONNECT] + [EXTRA_TARGET] (a `ConnectTarget` JSON), or by Android for an always-on VPN (then it connects to the last target).
 */
class FoxyVpnService : VpnService() {
    private val crash: CoroutineExceptionHandler = CoroutineExceptionHandler { _, e ->
        // A binding or engine failure must not take the app down with a live tunnel: report it and stop.
        Log.e(TAG, "service failure", e)
        state.value = errorEvent(e.message ?: e.javaClass.simpleName)
        scope.launch { lock.withLock { stopEngines(); session = null; endIfIdle() } }
    }
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + crash)
    private val lock = Mutex()
    private val app get() = application as FoxyApp
    @Volatile private var session: FoxySession? = null
    private var wakeJob: Job? = null
    private var handles = listOf<Long>()
    /** What a balancer's health check probes through (the readiness probe's exit); null = not probed. */
    private var prober: ((String, Int) -> Boolean)? = null
    @Volatile private var network: JsonObject? = null
    /**
     * Routed L3 (`AllRules`): the front router (engine kind, config: sing-box or Xray, the tun core) that runs once
     * the L3 engine sits on the bridge.
     */
    @Volatile private var front: Pair<Int, String>? = null
    /** The bridge account in the slots core last generated with (`Slots.l3_bridge`). */
    @Volatile private var bridge: Engines.Bridge? = null
    @Volatile private var underlying: Network? = null
    /** The last [slotsJson]'s answers (Settings › Server address lookup), for the userspace L3 clients. */
    @Volatile private var serverIps: Map<String, List<String>> = emptyMap()
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var hosts: List<String> = emptyList()
    /** Set in onDestroy (under [lock]): a connect queued behind it must not start engines for a dead service. */
    private var dead = false
    /** The newest start: [endIfIdle] stops the service only if no start came after it. */
    @Volatile private var lastStartId = 0
    /** The connect in progress: a disconnect or a newer connect cancels it before it starts engines. */
    @Volatile private var connecting: Job? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        // no session, no tunnel to keep sockets out of: the system refuses protect then, which would fail every
        // latency probe started after a disconnect while this service lingers
        live = this
        // never throws into native code: JNA would turn an exception into a silent 0 ("protect failed")
        Engines.setHost(ProtectFn { fd ->
            try { if (protectFd(fd) || session == null) 1 else 0 } catch (t: Throwable) { Log.e(TAG, "protect($fd) threw", t); 0 }
        }, OpenTunFn { json -> openTun(json) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_DISCONNECT) {
            connecting?.cancel() // a Disconnect wins over a connect still preparing (downloads, the plan)
            scope.launch { disconnect(startId) }
        } else {
            goForeground(false)
            val target = intent?.getStringExtra(EXTRA_TARGET)
            connecting?.cancel() // the newest connect wins
            connecting = scope.launch { connect(target, startId) }
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        connecting?.cancel()
        scope.launch { disconnect(null) }
    }

    override fun onDestroy() {
        Engines.setUnderlyingNetwork(0)
        netCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        runBlocking {
            lock.withLock {
                dead = true
                stopEngines()
                session = null
            }
        }
        Engines.clearHost()
        scope.cancel()
        if (live === this) live = null
        guardTeardown(applicationContext)
        super.onDestroy()
    }

    private suspend fun connect(targetJson: String?, startId: Int) = lock.withLock {
        if (dead) return@withLock
        // re-registers this app as the VPN owner: after our previous VPN went down, Android refused protect() to a
        // connect that didn't come through the app's consent check (a server picked in the list, a switch, the
        // widget), so the engine's own server connection failed at once ("server didn't respond")
        if (VpnService.prepare(this@FoxyVpnService) != null) {
            Log.e(TAG, "connect: the VPN consent is gone")
            state.value = errorEvent(getString(R.string.tile_failed))
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelfResult(startId); guardTeardown(applicationContext); return@withLock
        }
        val core = app.core
        val target = targetJson ?: core.lastTarget().takeIf { it != "null" }
        if (target == null) {
            Log.w(TAG, "nothing to connect to"); stopSelfResult(startId); guardTeardown(applicationContext); return@withLock
        }
        watchNetwork()
        Log.i(TAG, "---- session start: $target")
        session?.let { old ->
            runStep(old, old.stop(now()))
            Log.i(TAG, "switch: the previous session stopped; this app owns a VPN network: ${ownsVpn(this@FoxyVpnService)}; " +
                "underlying $underlying, a VPN: ${underlying?.let { getSystemService(ConnectivityManager::class.java).getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }}")
        }
        session = null
        runCatching { Geo.ensure(this@FoxyVpnService, core, assetDir()) }.onFailure { Log.w(TAG, "geo: $it") }
        // the provider geo files the plan waits for (geoip, then geosite): download each, then ask again
        try {
            val fetched = mutableSetOf<String>()
            while (true) {
                val url = core.pendingAsset(target) ?: break
                check(fetched.add(url)) { "$url is still pending after its download" }
                app.store.importer.fetchAsset(url, null, assetDir())
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e // a disconnect, not a failed download
            Log.e(TAG, "provider geo: $e")
            state.value = errorEvent(e.message ?: "", "diag-asset-failed")
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelfResult(startId); guardTeardown(applicationContext); return@withLock
        }
        currentCoroutineContext().ensureActive() // cancelled while downloading: no session starts
        // safety net only: rule sets are converted when geo files arrive (import, update); this makes what is still missing
        runCatching { Geo.prepare(this@FoxyVpnService, core, assetDir(), target) }.onFailure { Log.w(TAG, "geo: $it") }
        runCatching { Engines.setAssetDir(assetDir().path) }.logged(TAG, "engine asset dir")
        val plan = try {
            core.connectPlan(target)
        } catch (e: Exception) {
            Log.e(TAG, "connect plan: $e")
            state.value = errorEvent(e.message ?: "")
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelfResult(startId); guardTeardown(applicationContext); return@withLock
        }
        currentCoroutineContext().ensureActive()
        core.setLastTarget(target)
        hosts = planHosts(plan)
        val s = FoxySession(slotsJson())
        session = s
        runStep(s, s.start(now(), plan))
    }

    /** [startId] null = revoked by the system. A newer start (a connect right after) keeps the service. */
    private suspend fun disconnect(startId: Int?) = lock.withLock {
        session?.let { runStep(it, it.stop(now())) }
        session = null
        wakeJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (startId == null) stopSelf() else stopSelfResult(startId)
        guardTeardown(applicationContext)
    }

    /**
     * Runs one `Step` JSON: its effects in order, then its wake; facts the effects produce (Up, Failed, asset
     * answers) are fed back only afterwards, so their steps never interleave with this one's. [lock] held.
     */
    private fun runStep(s: FoxySession, stepJson: String) {
        val step = Json.parseToJsonElement(stepJson).jsonObject
        Log.d(TAG, "step: " + step["effects"]!!.jsonArray.joinToString { e ->
            if (e is JsonObject) e.keys.first() + if (e.containsKey("Emit")) " " + e["Emit"]!!.jsonObject["state"] else "" else e.toString()
        } + " wake=" + step["next_wake"])
        val facts = mutableListOf<() -> String?>()
        for (e in step["effects"]!!.jsonArray) {
            when {
                e is JsonPrimitive && e.content == "StopEngines" -> stopEngines()
                e is JsonObject && e.containsKey("Start") -> facts += startEngines(s, e["Start"]!!.jsonObject)
                e is JsonObject && e.containsKey("NeedAssets") -> facts += answerAssets(s, e["NeedAssets"]!!.jsonArray)
                e is JsonObject && e.containsKey("Emit") -> emit(e["Emit"].toString())
                e is JsonObject && e.containsKey("Probe") -> probe(s, e["Probe"]!!.jsonObject)
            }
        }
        // Each step's wake replaces the last one; none = wait for the next input.
        wakeJob?.cancel()
        wakeJob = null
        step["next_wake"]?.jsonPrimitive?.longOrNull?.let { at ->
            wakeJob = scope.launch {
                delay((at - now().toLong()).coerceAtLeast(0))
                lock.withLock { if (session === s) runStep(s, s.wake(now())) }
            }
        }
        for (f in facts) if (session === s) f()?.let { runStep(s, it) }
    }

    private fun answerAssets(s: FoxySession, assets: JsonArray): List<() -> String> {
        val dir = assetDir()
        return assets.map { a ->
            val o = a.jsonObject
            val file = o["sha256"]!!.jsonPrimitive.content + "." + o["format"]!!.jsonPrimitive.content.lowercase()
            val held = File(dir, file).exists()
            if (!held) Log.w(TAG, "asset missing: $a")
            val fact: () -> String = { if (held) s.assetStored(now(), a.toString()) else s.assetFailed(now(), a.toString()) }
            fact
        }
    }

    /** Starts the engines; returns the fact to report (Up or Failed). */
    private fun startEngines(s: FoxySession, start: JsonObject): () -> String? {
        network = start["network"]?.jsonObject
        Log.i(TAG, "start: ${network?.get("mode")?.jsonPrimitive?.contentOrNull} mode")
        // what live info tells the user this attempt doesn't apply (an ignored traffic mode, skipped rules)
        (network?.get("notices") as? JsonArray)?.forEach { Log.i(TAG, "notice: ${it.jsonPrimitive.content}") }
        engineState.value = engineLabel(start)
        lanState.value = (network?.get("lan_ports") as? JsonArray)?.mapNotNull { it.jsonPrimitive.intOrNull }.orEmpty()
        val started = mutableListOf<Long>()
        return try {
            val l3 = start["l3"] as? JsonObject
            // JSON null arrives as JsonNull, not Kotlin null: compare the contents
            front = if (l3 == null) null else start["sing_box"]?.jsonPrimitive?.contentOrNull?.let { Engines.SING_BOX to it }
                ?: start["xray"]?.jsonPrimitive?.contentOrNull?.let { Engines.XRAY to it }
            if (l3?.get("engine")?.jsonPrimitive?.content == "SystemVpn") {
                startSystemVpn(s, l3["config"]!!.jsonPrimitive.content)
                return { null } // Up / Failed arrive when the link negotiated or failed
            }
            val wgHandle = l3?.let { startL3(it) }?.also { started += it }
            var xrayHandle: Long? = null
            var singBoxHandle: Long? = null
            start["xray"]?.jsonPrimitive?.contentOrNull?.let { cfg ->
                // Engine per server: in TUN mode Xray runs its own TUN; this service builds the interface
                // JSON null arrives as JsonNull, not Kotlin null: compare the contents
                if (start["sing_box"]?.jsonPrimitive?.contentOrNull == null &&
                    network?.get("tun")?.jsonPrimitive?.contentOrNull != null) openXrayTun(cfg)
                started += Engines.start(Engines.XRAY, cfg).also { xrayHandle = it }
            }
            start["sing_box"]?.jsonPrimitive?.contentOrNull?.let { started += Engines.start(Engines.SING_BOX, it).also { h -> singBoxHandle = h } }
            handles = started
            // A server is Up once it carries traffic, not when its engine started (a dead server looked Connected):
            // WireGuard by its handshake; sing-box's endpoint or proxy outbound and Xray's first outbound by a
            // request through them. No answer before core's handshake deadline = Unreachable.
            val sb = start["sing_box"]?.jsonPrimitive?.contentOrNull
            val xr = start["xray"]?.jsonPrimitive?.contentOrNull
            val sbExit = sb?.let(::singBoxExit)
            prober = when {
                sbExit == "tunnel" -> singBoxHandle?.let { h -> { u: String, t: Int -> Engines.probe(h, "tunnel", u, t) } }
                l3 == null && sbExit == "proxy" -> singBoxHandle?.let { h -> { u: String, t: Int -> Engines.probe(h, "proxy", u, t) } }
                xr != null && l3 == null && xrayCarries(xr) -> xrayHandle?.let { h -> { u: String, t: Int -> Engines.probe(h, "", u, t) } }
                else -> null
            }
            val ready: (() -> Boolean)? = when {
                wgHandle != null -> { { Engines.awgHandshaken(wgHandle) } }
                sbExit == "tunnel" -> singBoxHandle?.let { h -> { Engines.probe(h, "tunnel", probeUrl()) } }
                l3 == null && sbExit == "proxy" -> singBoxHandle?.let { h -> { Engines.probe(h, "proxy", probeUrl()) } }
                xr != null && l3 == null && xrayCarries(xr) -> xrayHandle?.let { h -> { Engines.probe(h, "", probeUrl()) } }
                else -> null
            }
            if (ready != null) {
                awaitReady(s, ready)
                return { null }
            }
            // Nothing carries a server (direct-only routing): Up once the engines run.
            val up: () -> String? = { s.up(now()) }
            up
        } catch (e: EngineException) {
            handles = started
            Log.e(TAG, "engine start: ${e.message}")
            val failed: () -> String? = { s.failed(now(), "EngineStart", e.message ?: "") }
            failed
        }
    }

    /** Polls [ready] off the lock and reports Up once it holds, while [s] is still the session. */
    private fun awaitReady(s: FoxySession, ready: () -> Boolean) {
        scope.launch(Dispatchers.IO) {
            while (lock.withLock { session === s }) {
                if (runCatching(ready).getOrDefault(false)) {
                    lock.withLock { if (session === s) runStep(s, s.up(now())) }
                    return@launch
                }
                delay(300)
            }
        }
    }

    /** Xray's first outbound carries a server (a proxy or WireGuard), not only freedom / blackhole. */
    private fun xrayCarries(cfg: String) = runCatching {
        Json.parseToJsonElement(cfg).jsonObject["outbounds"]!!.jsonArray[0].jsonObject["protocol"]?.jsonPrimitive?.contentOrNull !in
            setOf(null, "freedom", "blackhole", "dns")
    }.getOrDefault(false)

    /** The sing-box exit to probe: its L3 endpoint ("tunnel"), else its server outbound ("proxy"). */
    private fun singBoxExit(cfg: String): String? = runCatching {
        val o = Json.parseToJsonElement(cfg).jsonObject
        fun has(k: String, tag: String) = o[k]?.jsonArray?.any { it.jsonObject["tag"]?.jsonPrimitive?.contentOrNull == tag } == true
        when {
            has("endpoints", "tunnel") -> "tunnel"
            has("outbounds", "proxy") || has("endpoints", "proxy") -> "proxy"
            else -> null
        }
    }.getOrNull()

    /** Settings' real-delay URL (generate_204 by default): what readiness probes fetch through the tunnel. */
    private fun probeUrl(): String = runCatching {
        Json.parseToJsonElement(app.core.settings()).jsonObject["latency_url"]?.jsonPrimitive?.contentOrNull
    }.getOrNull() ?: "https://www.gstatic.com/generate_204"

    /**
     * WireGuard and AmneziaWG on amneziawg-go: on the VPN interface built here with the plan's routes
     * (`tunnel_routes`), or, routed (`AllRules`), on the bridge's netstack behind sing-box's front router, which
     * then owns the VPN interface (started by the caller).
     */
    private fun startL3(l3: JsonObject): Long {
        val engine = l3["engine"]!!.jsonPrimitive.content
        val config = l3["config"]!!.jsonPrimitive.content
        when (engine) {
            "WireGuardNt", "AmneziaWg" -> {
                val routes = (network?.get("tunnel_routes") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
                val wg = wgRunner(config)
                if (front != null) {
                    val dns = wg.dns.ifEmpty { (network?.get("dns") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty() }
                    return Engines.awgBridge(wg.uapi, wg.addresses, dns, wg.mtu.toInt(), bridge ?: throw EngineException("no L3 bridge account"))
                }
                val b = Builder().setSession(getString(R.string.app_name)).setMtu(wg.mtu.toInt())
                if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
                wg.addresses.forEach { a -> val (ip, len) = a.split('/'); b.addAddress(ip, len.toInt()) }
                (wg.dns.ifEmpty { (network?.get("dns") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty() }).forEach { b.addDnsServer(it) }
                routes.forEach { r -> val (ip, len) = r.split('/'); b.addRoute(ip, len.toInt()) }
                underlying?.let { b.setUnderlyingNetworks(arrayOf(it)) }
                PerApp.apply(this, b)
                val pfd = b.establish() ?: throw EngineException("VPN permission not granted")
                val h = Engines.awgStartFd(pfd.detachFd().also { tunFds += it }, wg.uapi)
                // its UDP sockets leave outside the tunnel; protected here after the start, as wireguard-android does
                for (v6 in 0..1) {
                    val fd = Engines.awgSocket(h, v6)
                    if (fd >= 0 && !protectFd(fd)) {
                        Engines.stop(h)
                        throw EngineException("VpnService.protect failed (IPv${if (v6 == 0) 4 else 6})")
                    }
                }
                return h
            }
            else -> throw EngineException("$engine is not available on Android yet")
        }
    }

    /**
     * IKEv2, L2TP, SSTP and PPTP in Foxy's own userspace clients (no OS VPN types on Android). The server is
     * resolved on the physical network; the engine builds the VPN interface through openTun once PPP is up.
     * Limitation: a disconnect during the (<= 30 s) negotiation waits for it to finish, then stops the link.
     */
    private fun startSystemVpn(s: FoxySession, profileJson: String) {
        fun fact(f: () -> String) = scope.launch { lock.withLock { if (session === s) runStep(s, f()) } }
        val p = Json.parseToJsonElement(profileJson).jsonObject
        val kind = p["kind"]?.jsonPrimitive?.content ?: "ikev2"
        val host = p["host"]!!.jsonPrimitive.content
        fun resolve(): java.net.InetAddress = serverIps[host]?.firstOrNull()?.let { java.net.InetAddress.getByName(it) }
            ?: (underlying?.getAllByName(host) ?: java.net.InetAddress.getAllByName(host)).first()
        fun str(k: String) = p[k]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (kind == "ikev2" || kind == "l2tp") {
            val l2tp = kind == "l2tp"
            scope.launch(Dispatchers.IO) {
                val ip = try { resolve() } catch (e: Exception) {
                    fact { s.failed(now(), "DnsFailed", e.message ?: host) }; return@launch
                }
                val psk = if (l2tp || str("ikev2_auth") == "psk") str("psk") else ""
                try {
                    Ike.start(
                        ip.hostAddress!!, host, str("username"), str("password"), psk, str("remote_id"), str("local_id"),
                        ikev1 = l2tp, transport = l2tp,
                        protect = IkeProtect { fd -> if (protectFd(fd)) 1 else 0 },
                        // a stale attempt (the user switched while it negotiated) must never replace the current interface
                        openTun = IkeOpenTun { spec -> if (session !== s) -1 else if (front == null) openTunSpec(spec) else frontTunSpec(spec) },
                        status = IkeStatus { code, text ->
                            Log.i("ike", "$code $text")
                            when (code) {
                                1 -> if (!l2tp) fact { s.up(now()) } else scope.launch(Dispatchers.IO) {
                                    // IPsec is up: L2TP and PPP run in the engine library over its socketpair
                                    val h = try { opening(s) { Engines.l2tpStart(Ike.l2tpFd(), profileJson) } } catch (e: Exception) {
                                        Log.e("l2tp", "${e.message}")
                                        fact { s.failed(now(), "EngineStart", e.message ?: "") }; return@launch
                                    }
                                    val current = lock.withLock { if (session === s) { handles = listOf(h); true } else false }
                                    if (!current) { runCatching { Engines.stop(h) }.logged(TAG, "engine stop"); return@launch }
                                    fact { s.up(now()) }
                                    Engines.pppWait(h)?.let { why -> fact { s.failed(now(), "TunnelLost", why) } }
                                }
                                2 -> fact { s.failed(now(), if (text.startsWith("unreachable")) "Unreachable" else "EngineStart", text) }
                                3 -> fact { s.failed(now(), "TunnelLost", text) }
                            }
                        },
                    )
                } catch (e: Throwable) {
                    // UnsatisfiedLinkError: a build without the strongSwan engine (engines/ike/build.sh)
                    val why = if (e is UnsatisfiedLinkError) "The IKEv2 / L2TP engine isn't in this build" else e.message ?: e.javaClass.simpleName
                    Log.e(TAG, "ike: $e")
                    fact { s.failed(now(), "EngineStart", why) }
                }
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            val h = try {
                when (kind) {
                    "sstp" -> {
                        val port = p["port"]?.jsonPrimitive?.intOrNull ?: 443
                        val ip = resolve()
                        opening(s) { Engines.sstpStart(profileJson, java.net.InetSocketAddress(ip, port).let { "${it.address.hostAddress.let { a -> if (':' in a) "[$a]" else a }}:${it.port}" }) }
                    }
                    "pptp" -> throw EngineException(getString(R.string.pptp_needs_root))
                    else -> throw EngineException("$kind is not available on Android yet")
                }
            } catch (e: Exception) {
                Log.e(TAG, "system vpn: $e")
                val m = e.message.orEmpty()
                // the engine's dial/TLS errors mean the server wasn't reached; auth and config failures are EngineStart
                val kind = when {
                    e is java.net.UnknownHostException -> "DnsFailed"
                    m.startsWith("server certificate:") -> "ServerCertificate"
                    m.startsWith("dial ") || "i/o timeout" in m || "connection refused" in m || "TLS with" in m -> "Unreachable"
                    else -> "EngineStart"
                }
                fact { s.failed(now(), kind, m) }
                return@launch
            }
            val current = lock.withLock { if (session === s) { handles = listOf(h); true } else false }
            if (!current) { runCatching { Engines.stop(h) }.logged(TAG, "engine stop"); return@launch }
            fact { s.up(now()) }
            val why = Engines.pppWait(h) ?: return@launch
            Log.w(TAG, "system vpn ended: $why")
            fact { s.failed(now(), "TunnelLost", why) }
        }
    }

    /**
     * Xray's own TUN (engine per server): the VPN interface from its tun inbound's `gateway`, `mtu` and `dns`,
     * every route (IPv6 too when it has a v6 address, else IPv6 stays outside like sing-box's `Leave`), per-app
     * rules; Xray takes the fd from `xray.tun.fd`.
     */
    private fun openXrayTun(xrayCfg: String) {
        val tun = Json.parseToJsonElement(xrayCfg).jsonObject["inbounds"]!!.jsonArray
            .map { it.jsonObject }.first { it["protocol"]?.jsonPrimitive?.contentOrNull == "tun" }["settings"]!!.jsonObject
        val b = Builder().setSession(getString(R.string.app_name))
        tun["mtu"]?.jsonPrimitive?.intOrNull?.let { b.setMtu(it) }
        var v6 = false
        tun["gateway"]?.jsonArray?.forEach { g ->
            val (a, l) = g.jsonPrimitive.content.split('/')
            b.addAddress(a, l.toInt())
            v6 = v6 || ':' in a
        }
        b.addRoute("0.0.0.0", 0)
        if (v6) b.addRoute("::", 0)
        tun["dns"]?.jsonArray?.forEach { b.addDnsServer(it.jsonPrimitive.content) }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        underlying?.let { b.setUnderlyingNetworks(arrayOf(it)) }
        PerApp.apply(this, b)
        val fd = b.establish()?.detachFd() ?: throw EngineException("VPN permission not granted")
        tunFds += fd
        xrayTun = fd
        Engines.setXrayTunFd(fd)
    }

    /** IKE's interface settings ("addr", "dns", "mtu" lines) -> [frontTun]. */
    private fun frontTunSpec(spec: String): Int {
        val lines = spec.lines().mapNotNull { l -> l.split(' ', limit = 2).takeIf { it.size == 2 } }
        return frontTun(lines.filter { it[0] == "addr" }.map { it[1] }, lines.filter { it[0] == "dns" }.map { it[1] },
            lines.firstOrNull { it[0] == "mtu" }?.get(1)?.toIntOrNull() ?: 1400)
    }

    /**
     * Routed L3 (`AllRules`): the packet engine (IKE, PPP) gets one end of a socketpair
     * into the bridge's netstack instead of a VPN interface; the front router (sing-box, or Xray on its own TUN)
     * then owns the VPN interface
     * and its "tunnel" exit is the bridge's password SOCKS5 server. Called on the engine's thread.
     */
    private fun frontTun(addrs: List<String>, dns: List<String>, mtu: Int): Int = try {
        val (kind, cfg) = front ?: error("no front router")
        val (h, fd) = Engines.l3Bridge(addrs, dns, mtu, bridge ?: error("no L3 bridge account"))
        handles = handles + h
        val s = session
        // not on this thread: it is inside the engine's callback, and sing-box calls back into Kotlin (openTun)
        scope.launch {
            val r = runCatching { if (kind == Engines.XRAY) openXrayTun(cfg); Engines.start(kind, cfg) }
            lock.withLock {
                r.onSuccess { sb -> if (session === s) handles = handles + sb else runCatching { Engines.stop(sb) } }
                    .onFailure { e -> Log.e(TAG, "front router: $e"); if (s != null && session === s) runStep(s, s.failed(now(), "EngineStart", e.message ?: "")) }
            }
        }
        fd
    } catch (e: Exception) {
        Log.e(TAG, "front tun: $e"); -1
    }

    /**
     * The system VPN engines' collected interface settings ("addr", "route", "exclude", "dns",
     * "mtu" lines) → VpnService. IP-only routing rules (the plan's `tunnel_routes`) replace the server's routes;
     * its DNS servers stay inside.
     */
    private fun openTunSpec(spec: String): Int = try {
        val b = Builder().setSession(getString(R.string.app_name))
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        val ipOnly = (network?.get("tunnel_routes") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
        fun cidr(v: String, f: (String, Int) -> Unit) { val (a, l) = v.split('/'); f(a, l.toInt()) }
        for (line in spec.lines()) {
            val (k, v) = line.split(' ', limit = 2).takeIf { it.size == 2 } ?: continue
            when (k) {
                "addr" -> cidr(v) { a, l -> b.addAddress(a, l) }
                "route" -> if (ipOnly.isEmpty()) cidr(v) { a, l -> b.addRoute(a, l) }
                "exclude" -> if (ipOnly.isEmpty() && Build.VERSION.SDK_INT >= 33) cidr(v) { a, l -> b.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName(a), l)) }
                "dns" -> { b.addDnsServer(v); if (ipOnly.isNotEmpty()) b.addRoute(v, if (':' in v) 128 else 32) }
                "mtu" -> b.setMtu(v.toInt())
            }
        }
        ipOnly.forEach { r -> cidr(r) { a, l -> b.addRoute(a, l) } }
        underlying?.let { b.setUnderlyingNetworks(arrayOf(it)) }
        PerApp.apply(this, b)
        b.establish()?.detachFd()?.also { tunFds += it } ?: -1
    } catch (e: Exception) {
        Log.e(TAG, "vpn tun: $e"); -1
    }

    /**
     * VpnService.protect, with one retry after re-preparing: Android has refused it right after our previous VPN
     * went down. Logged, so a refusal is never silent.
     */
    private fun protectFd(fd: Int): Boolean {
        if (protect(fd)) return true
        val again = VpnService.prepare(this) == null && protect(fd)
        // the VPN owner may bind its sockets to the physical network outright: the same escape, another way in
        val bound = again || underlying?.let { n ->
            val pfd = android.os.ParcelFileDescriptor.adoptFd(fd)
            try { n.bindSocket(pfd.fileDescriptor); true } catch (e: Exception) { Log.w(TAG, "bindSocket($fd): $e"); false } finally { pfd.detachFd() }
        } == true
        Log.w(TAG, "protect($fd) refused; re-preparing: ${if (again) "ok" else "refused"}; bound to the physical network: $bound")
        return bound
    }

    /**
     * Runs one engine stop, waiting at most 3 s: a stop that hangs in native code must not hold the session lock
     * (the session would freeze showing its old state while the tunnel is gone). A stuck one is logged and left.
     */
    private fun stopBounded(what: String, stop: () -> Unit) {
        val t = Thread({ runCatching(stop).onFailure { Log.w(TAG, "$what stop: $it") } }, "stop-$what")
        t.isDaemon = true
        t.start()
        t.join(3000)
        if (t.isAlive) { Log.e(TAG, "$what stop is stuck after 3 s; going on without it") }
    }

    /** A balancer health check (USUB §4.6) off the lock; the answer counts only for the engines it probed. */
    private fun probe(s: FoxySession, p: JsonObject) {
        val check = prober ?: return
        val gen = handles
        val url = p["url"]!!.jsonPrimitive.content
        val timeout = p["timeout_ms"]?.jsonPrimitive?.intOrNull ?: 5000
        scope.launch(Dispatchers.IO) {
            val ok = runCatching { check(url, timeout) }.logged(TAG, "health check").getOrDefault(false)
            Log.i(TAG, "health check $url: ${if (ok) "ok" else "failed"}")
            lock.withLock { if (session === s && handles === gen) runStep(s, s.probeResult(now(), ok)) }
        }
    }

    private fun stopEngines() {
        prober = null
        Log.d(TAG, "stop: engines $handles")
        stopBounded("ike") { Ike.stop() }
        Log.d(TAG, "stop: ike done")
        val stopped = handles
        handles.asReversed().forEach { h ->
            val t0 = SystemClock.elapsedRealtime()
            stopBounded("engine $h") { Engines.stop(h) }
            Log.d(TAG, "stop: engine $h took ${SystemClock.elapsedRealtime() - t0} ms")
        }
        handles = emptyList()
        // Xray reads a dup of the interface and leaves the original with the app (xray-core tun_android.go):
        // the app closes it, else the interface outlives the engine
        xrayTun?.let { fd -> xrayTun = null; tunFds.remove(fd); runCatching { android.os.ParcelFileDescriptor.adoptFd(fd).close() } }
        if (stopped.isNotEmpty()) releaseTuns(stopped)
        engineState.value = null
        lanState.value = emptyList()
    }

    /**
     * No engine runs now, so no VPN interface may stay open: an engine that didn't close its tun fd would keep the
     * interface up and blackhole the device. Every fd still on /dev/tun is revoked with dup2(/dev/null) — not
     * close: the number stays taken, so the engine's own late close can't hit a reused fd. If the interface still
     * stands (a syscall in flight holds it), the engine log and its goroutine stacks go to logcat.
     */
    private fun releaseTuns(stopped: List<Long>) {
        val left = File("/proc/self/fd").listFiles().orEmpty().mapNotNull { f ->
            runCatching { f.name.toInt() to android.system.Os.readlink(f.path) }.getOrNull()?.takeIf { it.second == "/dev/tun" }
        }
        if (left.isNotEmpty()) {
            Log.e(TAG, "stop: engines $stopped left tun fds open: $left (handed out: $tunFds); revoking them")
            runCatching {
                val devNull = android.system.Os.open("/dev/null", android.system.OsConstants.O_RDWR, 0)
                try { left.forEach { (n, _) -> android.system.Os.dup2(devNull, n) } } finally { android.system.Os.close(devNull) }
            }.onFailure { Log.e(TAG, "stop: revoking tun fds failed: $it") }
        }
        tunFds.clear()
        var up = ownsVpn(applicationContext)
        for (i in 0 until 20) { if (!up) break; Thread.sleep(50); up = ownsVpn(applicationContext) }
        Log.i(TAG, "stop: engines $stopped; tun fds left ${left.map { it.first }}; VPN interface still up: $up")
        if (up) {
            Engines.dumpGoroutines()
        }
    }

    /** The VPN interface fd Xray's TUN inbound got: the app's to close (see [stopEngines]). */
    @Volatile private var xrayTun: Int? = null

    /** The tun fds handed to engines in this session (logged against what a stop leaves open). */
    private val tunFds = java.util.concurrent.CopyOnWriteArrayList<Int>()

    private var shownState: String? = null

    private fun emit(eventJson: String) {
        if (Build.VERSION.SDK_INT >= 29) AlwaysOn.remember(this, isAlwaysOn, isLockdownEnabled)
        state.value = eventJson
        runCatching { app.core.reportSession(eventJson) }.logged(TAG, "report session")
        // the notification changes only with the state, never per event (battery; no live rates in it)
        val variant = Regex("\"state\":\\{?\"?(\\w+)").find(eventJson)?.groupValues?.get(1)
        // a session that ended in Error must not leave a "Connecting" notification behind (the status bar and the
        // app must always agree): the service goes; the app keeps showing the error from [state]
        if (variant == "Error") {
            Log.e(TAG, "state: $eventJson")
            shownState = null; endIfIdle(); return
        }
        if (variant != shownState) { Log.i(TAG, "state: $eventJson"); shownState = variant; goForeground(eventJson.contains("\"Connected\"")) }
    }

    /**
     * The session is over (an error, a crash): its engines stop now, whatever core's step still holds, then the
     * notification goes and the service stops, unless a newer connect / disconnect already arrived. [lock] held.
     */
    private fun endIfIdle() {
        stopEngines()
        session = null
        wakeJob?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastStartId)
        guardTeardown(applicationContext)
    }

    private fun goForeground(connected: Boolean) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, FoxyVpnService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE)
        val server = app.store.state.value.shown?.name ?: getString(R.string.app_name)
        val public = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(getString(R.string.app_name)).setContentText(getString(R.string.notif_public)).build()
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(server)
            .setContentText(getString(if (connected) R.string.notif_connected else R.string.notif_connecting))
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
        // the guide: no disconnect control while Android keeps the VPN always on
        val alwaysOn = Build.VERSION.SDK_INT >= 29 && isAlwaysOn
        if (!alwaysOn) b.addAction(Notification.Action.Builder(null, getString(if (connected) R.string.notif_disconnect else R.string.notif_cancel), stop).build())
        val n = b.build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        else startForeground(NOTIF_ID, n)
    }

    /**
     * The session a PPP start (SSTP, L2TP) runs for, on its thread: the engine calls [openTun] back synchronously on
     * that thread, which then refuses the interface to an attempt that is no longer current.
     */
    private val opener = ThreadLocal<FoxySession?>()
    private fun <T> opening(s: FoxySession, f: () -> T): T {
        opener.set(s)
        try { return f() } finally { opener.remove() }
    }

    /** Called by sing-box (a Go thread) while it starts: builds the VPN interface, returns the detached fd. */
    private fun openTun(optionsJson: String): Int = try {
        val o = Json.parseToJsonElement(optionsJson).jsonObject
        val ppp = o.containsKey("ppp_dns") // SSTP / L2TP asking for their link's interface (else sing-box)
        // a PPP start that outlived its session (the user switched during the <= 30 s negotiation) gets no interface
        opener.get()?.let { if (it !== session) { Log.w(TAG, "openTun: refused a stale attempt"); return -1 } }
        fun list(key: String) = (o[key] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
        if (ppp && front != null) return frontTun(list("inet4"), list("ppp_dns"), o["mtu"]?.jsonPrimitive?.intOrNull ?: 1400)
        val ipOnly = if (ppp) (network?.get("tunnel_routes") as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty() else emptyList()
        val b = Builder().setSession(getString(R.string.app_name))
        o["mtu"]?.jsonPrimitive?.longOrNull?.let { if (it > 0) b.setMtu(it.toInt()) }
        fun each(key: String, f: (String, Int) -> Unit) = (o[key] as? JsonArray)?.forEach {
            val (addr, len) = it.jsonPrimitive.content.split("/")
            f(addr, len.toInt())
        }
        each("inet4") { a, l -> b.addAddress(a, l) }
        each("inet6") { a, l -> b.addAddress(a, l) }
        // IP-only routing rules replace a PPP link's routes; its DNS servers stay inside
        if (ipOnly.isEmpty()) each("routes") { a, l -> b.addRoute(a, l) }
        else (ipOnly + list("ppp_dns").map { "$it/32" }).forEach { r -> val (a, l) = r.split('/'); b.addRoute(a, l.toInt()) }
        // PPP links (SSTP, L2TP) bring the server's DNS; the proxy engines use the plan's
        ((o["ppp_dns"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: (network?.get("dns") as? JsonArray))?.forEach { b.addDnsServer(it.jsonPrimitive.content) }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        underlying?.let { b.setUnderlyingNetworks(arrayOf(it)) }
        PerApp.apply(this, b)
        val pfd = b.establish() ?: error("VPN permission not granted")
        pfd.detachFd().also { tunFds += it }
    } catch (e: Exception) {
        Log.e(TAG, "openTun: $e")
        -1
    }

    /** Tracks the best non-VPN network: the engines' default interface, the underlying network, resolution. */
    private fun watchNetwork() {
        if (netCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                if (n == underlying) return
                underlying = n
                Engines.setUnderlyingNetwork(n.networkHandle)
                Ike.networkChanged()
                cm.getLinkProperties(n)?.let(::pushInterface)
                setUnderlyingNetworks(arrayOf(n))
                // A new physical network restarts the attempt with freshly resolved hosts (core settles first).
                scope.launch { lock.withLock { session?.let { s -> runStep(s, s.networkChanged(now(), slotsJson())) } } }
            }
            override fun onLinkPropertiesChanged(n: Network, lp: LinkProperties) {
                if (n == underlying) pushInterface(lp)
            }
            override fun onLost(n: Network) {
                if (n != underlying) return
                underlying = null
                Engines.setUnderlyingNetwork(0)
                Engines.setDefaultInterface("", 0, emptyList())
                scope.launch { lock.withLock { session?.let { s -> runStep(s, s.networkChanged(now(), slotsJson())) } } }
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        // Seed synchronously so the first Start has a network (the callback fires later): the default network
        // while it isn't a VPN, else any internet network that isn't one.
        fun physical(n: Network) = cm.getNetworkCapabilities(n)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
        @Suppress("DEPRECATION")
        (cm.activeNetwork?.takeIf(::physical) ?: cm.allNetworks.firstOrNull(::physical))
            ?.let { n -> underlying = n; Engines.setUnderlyingNetwork(n.networkHandle); cm.getLinkProperties(n)?.let(::pushInterface) }
        // Limitation: below Android 12 the callback fires for every matching network, so the last one wins rather
        // than the best; upgrade to tracking capabilities per network if dual Wi-Fi + cellular misroutes there.
        if (Build.VERSION.SDK_INT >= 31) cm.registerBestMatchingNetworkCallback(req, cb, Handler(Looper.getMainLooper())) else cm.registerNetworkCallback(req, cb)
        netCallback = cb
    }

    private var pushed: Triple<String, Int, List<String>>? = null

    /** Tells the engines about the physical interface, only when it really changed (each push wakes sing-box). */
    private fun pushInterface(lp: LinkProperties) {
        val name = lp.interfaceName ?: return
        val key = Triple(name, lp.mtu, lp.linkAddresses.map { it.toString() })
        if (key == pushed) return
        pushed = key
        val mtu = if (Build.VERSION.SDK_INT >= 29 && lp.mtu > 0) lp.mtu else 1500
        Engines.setDefaultInterface(name, mtu, lp.linkAddresses.map { "${it.address.hostAddress}/${it.prefixLength}" })
    }

    /**
     * `Slots`. `tun_fd` only says "the OS hands the TUN over" (sing-box asks for it through [openTun]); server
     * hosts are resolved on the underlying network, so the lookup never enters the tunnel; the L3 bridge
     * gets a fresh port and password on every call (core's contract).
     */
    private fun slotsJson(): String {
        val net = underlying
        Log.d(TAG, "slots: network=$net hosts=${hosts.size}")
        val pass = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val acct = Engines.Bridge(port, "foxy", pass).also { bridge = it }
        return buildJsonObject {
            put("physical_if", JsonNull)
            put("tun_fd", if (net == null) JsonNull else JsonPrimitive(0))
            put("asset_dir", assetDir().path)
            putJsonObject("l3_bridge") { put("port", acct.port); put("user", acct.user); put("pass", acct.pass) }
            val found = ServerLookup.resolve(app.core, net, hosts).also { serverIps = it.ips }
            putJsonObject("server_ips") { for ((h, ips) in found.ips) put(h, JsonArray(ips.map(::JsonPrimitive))) }
            put("server_dns_fell_back", found.fellBack)
        }.toString()
    }

    private fun assetDir() = File(filesDir, "assets").also { it.mkdirs() }

    companion object {
        const val ACTION_CONNECT = "net.foxynet.foxy.CONNECT"
        const val ACTION_DISCONNECT = "net.foxynet.foxy.DISCONNECT"
        const val EXTRA_TARGET = "target"
        private const val TAG = "vpn"
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1

        private val state = MutableStateFlow<String?>(null)

        /** The running service, for [guardTeardown]'s "is a session still up" check. */
        @Volatile private var live: FoxyVpnService? = null

        /**
         * The last line of defence: a VPN interface that outlives its session cuts the user's internet with no way
         * back (the app shows disconnected, the system still routes into a dead tunnel). A few seconds after any
         * session ends, if this app still owns a VPN network and no session is up, the process ends: the kernel
         * closes every fd it held, so the interface goes too. A plain thread, so it runs after onDestroy as well.
         */
        fun guardTeardown(ctx: Context) {
            Thread({
                repeat(3) {
                    Thread.sleep(2000)
                    if (live?.session != null || !ownsVpn(ctx)) return@Thread
                }
                Log.e(TAG, "the VPN interface outlived its session: ending the process to release it")
                android.os.Process.killProcess(android.os.Process.myPid())
            }, "vpn-teardown-guard").apply { isDaemon = true }.start()
        }

        private fun ownsVpn(ctx: Context): Boolean {
            val cm = ctx.getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            return cm.allNetworks.any { n ->
                // before API 29 there is no owner uid: one VPN runs at a time, and right after our session it is ours
                cm.getNetworkCapabilities(n)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && (Build.VERSION.SDK_INT < 29 || it.ownerUid == android.os.Process.myUid()) } == true
            }
        }

        /** The last `SessionEvent` JSON (`null` = no session in this process yet). */
        val events: StateFlow<String?> get() = state

        private val engineState = MutableStateFlow<String?>(null)

        /** What carries the running attempt, for live info ("sing-box 1.14.6 + IKEV2"); null when stopped. */
        val engine: StateFlow<String?> get() = engineState

        private val lanState = MutableStateFlow<List<Int>>(emptyList())

        /** Local proxy ports the running attempt opened to the LAN (`NetworkPlan.lan_ports`); empty when stopped. */
        val lanPorts: StateFlow<List<Int>> get() = lanState

        /** Product names, not translated: the front engine (if any), then the L3 engine (if any). */
        private fun engineLabel(start: JsonObject): String? {
            val (xray, singBox) = uniffi.foxy.engineVersions().let { it[0] to it[1] }
            val sb = start["sing_box"]?.jsonPrimitive?.contentOrNull
            val front = when {
                sb != null -> "sing-box $singBox"
                start["xray"]?.jsonPrimitive?.contentOrNull != null -> "Xray $xray"
                else -> null
            }
            val l3 = (start["l3"] as? JsonObject)?.let { l ->
                when (val e = l["engine"]?.jsonPrimitive?.contentOrNull) {
                    "WireGuardNt", "AmneziaWg" -> "amneziawg-go"
                    "SystemVpn" -> runCatching { Json.parseToJsonElement(l["config"]!!.jsonPrimitive.content).jsonObject["kind"]!!.jsonPrimitive.content.uppercase() }.getOrDefault("VPN")
                    else -> e
                }
            }
            return listOfNotNull(front, l3).joinToString(" + ").ifEmpty { null }
        }

        private fun now() = SystemClock.elapsedRealtime().toULong()

        private fun errorEvent(detail: String, message: String = "diag-plan-failed") = buildJsonObject {
            putJsonObject("state") { putJsonObject("Error") { putJsonObject("diagnosis") {
                put("message", message); put("kind", JsonNull); put("server", JsonNull); put("detail", detail)
            } } }
            put("up_bytes", 0); put("down_bytes", 0); put("connected_ms", JsonNull)
        }.toString()

        fun connect(ctx: Context, targetJson: String) {
            ctx.startForegroundService(Intent(ctx, FoxyVpnService::class.java).setAction(ACTION_CONNECT).putExtra(EXTRA_TARGET, targetJson))
        }

        fun disconnect(ctx: Context) {
            ctx.startService(Intent(ctx, FoxyVpnService::class.java).setAction(ACTION_DISCONNECT))
        }
    }
}
