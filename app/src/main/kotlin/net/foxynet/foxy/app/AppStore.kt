package net.foxynet.foxy.app

import android.content.Context
import android.content.Intent
import net.foxynet.foxy.Log
import net.foxynet.foxy.logged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import net.foxynet.foxy.FoxyApp
import net.foxynet.foxy.ui.Strings
import net.foxynet.foxy.vpn.FoxyVpnService
import uniffi.foxy.FoxyCore

val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

/** core's `Server` (only what the screens read). */
@Serializable
data class Server(
    val id: Long,
    val group: Long,
    val position: Long = 0,
    val name: String,
    val protocol: String,
    val host: String = "",
    val port: Int = 0,
    val country: String? = null,
    val inert: Boolean = false,
    val display: Display = Display(),
    /** `[version, "<document>"]`; read only for a balancer's member count. */
    val data: JsonElement? = null,
)

/** core's `Group`; `kind` is `"User"` or `{"Subscription": {...}}`. */
@Serializable
data class Group(val id: Long, val name: String, val kind: JsonElement, val position: Long = 0) {
    val subscription: Boolean get() = kind is JsonObject
    /** core's `Subscription` object, for subscription groups. */
    val sub: JsonObject? get() = (kind as? JsonObject)?.get("Subscription") as? JsonObject
    val builtin: Boolean get() = id == MY_SERVERS

    companion object { const val MY_SERVERS = 1L }
}

/** A failed download of the provider geo file [url]; [since] (null: never downloaded) is when the copy in use was fetched (unix seconds). */
data class GeoFailure(val url: String, val file: String, val provider: String, val why: String, val since: Long?)

/** The routing-file update toast: an update the provider asked for, of files the app already holds. */
sealed interface GeoToast {
    /** Download progress, 0-100; -1 = size unknown. */
    data class Updating(val percent: Int) : GeoToast
    /** Rule sets converted / to convert; total < 0 = not counted yet. */
    data class Processing(val done: Int, val total: Int) : GeoToast
    /** The previous files stay in use; retried at the next subscription update. */
    data object Failed : GeoToast
}

/** The session as the UI shows it, from the runner's `SessionEvent`. */
sealed interface Conn {
    data object Disconnected : Conn
    data class Connecting(val server: Long) : Conn
    data class Connected(val server: Long, val connectedMs: Long?) : Conn
    data class Error(val message: String, val server: Long?) : Conn
}

data class Session(val conn: Conn = Conn.Disconnected, val up: Long = 0, val down: Long = 0, val notices: List<String> = emptyList(), val trafficMode: String? = null)

data class AppState(
    val groups: List<Group> = emptyList(),
    val servers: Map<Long, List<Server>> = emptyMap(),
    /** The server Connect uses next and the server list marks (core's last target, else the first one). */
    val selected: Server? = null,
    val session: Session = Session(),
    val loaded: Boolean = false,
    /** Last latency per server (on-demand tests only). */
    val latency: Map<Long, Latency> = emptyMap(),
    /** Servers whose latency test is running (each row shows a placeholder). */
    val testing: Set<Long> = emptySet(),
    /** Servers waiting in a latency run for their turn ("queued"). */
    val queued: Set<Long> = emptySet(),
    /** Public IP from the last user-triggered check; DNS servers of the network that carries traffic. */
    val ip: String? = null,
    val checkingIp: Boolean = false,
    /** What carries the session (live info). */
    val engine: String? = null,
    /** No language saved yet (first launch): ask for one. */
    val askLanguage: Boolean = false,
    /** USUB state per subscription group (login, notices, account, announcement). */
    val usub: Map<Long, UsubView> = emptyMap(),
    /** A provider geo file's update that failed while servers still use an older copy (the GeoUpdateFailed dialog). */
    val geoFailed: GeoFailure? = null,
    val geoToast: GeoToast? = null,
    /** Local proxy ports the running attempt opened to the LAN (Allow LAN connections). */
    val lanPorts: List<Int> = emptyList(),
) {
    val empty: Boolean get() = loaded && servers.values.all { it.isEmpty() }
    fun group(id: Long) = groups.firstOrNull { it.id == id }
    /** The session's server while one runs, else [selected]: what the card, notification, tile and widget show. A copy
     *  saved while connected is selected without moving the tunnel. */
    val shown: Server? get() {
        val id = when (val c = session.conn) { is Conn.Connecting -> c.server; is Conn.Connected -> c.server; is Conn.Error -> c.server; else -> null }
        return id?.let { i -> servers.values.firstNotNullOfOrNull { l -> l.firstOrNull { it.id == i } } } ?: selected
    }
}

/**
 * The application layer: the state the screens draw, fed by core's invalidation events and the VpnService's
 * session events, and the commands they send. Core calls run on [io] (never the main thread).
 */
class AppStore(private val app: FoxyApp) {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()
    private val _strings = MutableStateFlow(Strings.load(java.util.Locale.getDefault().language))
    val strings: StateFlow<Strings> = _strings.asStateFlow()
    private val core: FoxyCore get() = app.core

    // before init: its coroutines may read them before the constructor returns
    val importer by lazy { Importer(core) }
    val login by lazy { LoginFlow(core, importer, io) }
    private val tester by lazy { LatencyTester(app, core) { latencyUrl() } }
    private val runner by lazy {
        ProbeRunner(tester, { Log.i("latency", it) }, { id -> _state.value.servers.values.flatten().firstOrNull { it.id == id }?.let(::serverLabel) ?: "server $id" })
    }
    /** Latency runs going on: Stop, a connect or a disconnect cancels them. */
    private val runs = java.util.Collections.synchronizedSet(mutableSetOf<Job>())

    init {
        // the bundled geo set, registered once per install: rule sets are converted from it at import, not at connect
        io.launch { runCatching { net.foxynet.foxy.vpn.Geo.ensure(app, core, assetDir) }.logged("assets", "bundled geo") }
        // the saved language; none yet means first launch, which asks (the system's meanwhile)
        io.launch {
            val lang = runCatching { json.parseToJsonElement(core.settings()).jsonObject["language"]?.jsonPrimitive?.contentOrNull }.getOrNull().orEmpty()
            if (lang.isEmpty()) _state.update { it.copy(askLanguage = true) } else _strings.value = Strings.load(lang)
        }
        // Session events only mirror the runner (already in `session`): no DB reload for them (battery).
        io.launch {
            app.events.collect { e ->
                when {
                    // never asked: core's default (IP rules only) stands; All rules is in Settings
                    e == "\"AskL3Routing\"" -> {}
                    !e.startsWith("{\"Session\"") -> reload()
                }
            }
        }
        io.launch { FoxyVpnService.engine.collect { _state.value = _state.value.copy(engine = it) } }
        io.launch { FoxyVpnService.lanPorts.collect { _state.value = _state.value.copy(lanPorts = it) } }
        io.launch {
            var last: Any? = null
            FoxyVpnService.events.collect { e ->
                if (e == null) return@collect
                _state.value = _state.value.copy(session = session(e))
                // the widget follows the state, never the stats (battery)
                val conn = _state.value.session.conn
                // the state's kind and its server: a switch goes Connected(A) → Connected(B) without another kind between
                val key = conn::class to when (conn) { is Conn.Connected -> conn.server; is Conn.Connecting -> conn.server; else -> null }
                if (key != last) {
                    // a run measures the path as it was: a connect or a disconnect ends it
                    if (last != null) stopLatency()
                    // a looked-up public IP belongs to the path it was checked on: drop it when the state changes
                    if (last != null) { ipGen++; _state.value = _state.value.copy(ip = null, checkingIp = false) }
                    last = key
                    net.foxynet.foxy.vpn.FoxyWidget.refresh(app)
                    // a new connection shows its own public IP without a tap, and the ping tile the
                    // real delay through it (L2TP and SSTP have no other way to it on Android)
                    if (conn is Conn.Connected) {
                        checkIp()
                        _state.value.servers.values.flatten().firstOrNull { it.id == conn.server }?.let { sel ->
                            _state.update { it.copy(testing = it.testing + sel.id) }
                            io.launch {
                                val r = runCatching { tester.throughTunnel(sel) }.logged("latency", "server ${sel.id}").getOrNull()
                                _state.update { it.copy(latency = if (r != null) it.latency + (sel.id to r) else it.latency, testing = it.testing - sel.id) }
                            }
                        }
                    }
                }
            }
        }
        io.launch { reload() }
        watchGeo()
        runDue()
    }


    /**
     * The public IP, when the user asks and once after each connect: Cloudflare's `/cdn-cgi/trace` (the same provider
     * as the speed test). Through the tunnel when connected, since Foxy is inside its own VPN.
     */
    @Volatile private var ipGen = 0
    fun checkIp() {
        val gen = ++ipGen // a newer lookup (the state changed) wins: an older answer is for another path
        _state.value = _state.value.copy(checkingIp = true)
        io.launch {
            val ip = runCatching {
                (java.net.URL("https://www.cloudflare.com/cdn-cgi/trace").openConnection() as java.net.HttpURLConnection).run {
                    connectTimeout = 5000; readTimeout = 5000
                    // `key=value` lines; `ip=` is the address the request came from
                    try { inputStream.use { it.readBytes().decodeToString() }.lineSequence().firstOrNull { it.startsWith("ip=") }?.removePrefix("ip=")?.trim()?.takeIf { it.length <= 45 } } finally { disconnect() }
                }
            }.logged("ip", "public IP lookup").getOrNull()
            Log.i("ip", "public IP lookup: ${if (ip != null) "answered" else "no answer"}")
            if (gen == ipGen) _state.value = _state.value.copy(ip = ip, checkingIp = false)
        }
    }

    /** DNS servers of the default network right now (the tunnel's when connected); no network request. */
    fun dns(): String? {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        // the tunnel's DNS while a VPN is up: for the app that owns it, activeNetwork is the physical network
        @Suppress("DEPRECATION")
        val vpn = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true }
        return (vpn ?: cm.activeNetwork)?.let { cm.getLinkProperties(it) }?.dnsServers?.firstOrNull()?.hostAddress
    }

    /** This device's IPv4 address on the local network (Wi-Fi or Ethernet), for LAN clients; no network request. */
    fun lanIp(): String? = lanIp(app)

    /**
     * Subscription refreshes that are due (core's `due`), run only at app start, when the app comes to the
     * foreground: no background job or alarm (battery; a stale subscription refreshes on next open).
     */
    fun runDue() {
        io.launch {
            val d = runCatching { json.parseToJsonElement(core.due(System.currentTimeMillis() / 1000)).jsonObject }.logged("subscriptions", "due").getOrNull() ?: return@launch
            (d["specs"] as? kotlinx.serialization.json.JsonArray)?.forEach { spec ->
                val o = spec as? JsonObject ?: return@forEach
                // provider geo files: first download, and updates the provider asked for (core retries a failure later)
                o["FetchAsset"]?.jsonObject?.let { a -> updateGeo(a["url"]!!.jsonPrimitive.content, a["etag"]?.jsonPrimitive?.contentOrNull) }
                    ?: importer.refresh(o)
            }
            geoAfterRefresh()
            pruneAssets() // a refresh may have dropped or changed a provider's geo URL
        }
    }

    /** "Update now" for one subscription group. */
    fun refreshNow(group: Long): kotlinx.coroutines.Job =
        io.launch { runCatching { importer.refresh(json.parseToJsonElement(core.refreshSubscription(group, System.currentTimeMillis() / 1000)).jsonObject) }.logged("subscriptions", "refresh group $group"); geoAfterRefresh(); pruneAssets() }

    /** A refreshed subscription may ask for newer geo files (core's `due` says which): fetched now, not on a timer. */
    private fun geoAfterRefresh() {
        val d = runCatching { json.parseToJsonElement(core.due(System.currentTimeMillis() / 1000)).jsonObject }.logged("assets", "due after refresh").getOrNull() ?: return
        (d["specs"] as? kotlinx.serialization.json.JsonArray)?.forEach { spec ->
            (spec as? JsonObject)?.get("FetchAsset")?.jsonObject?.let { a -> updateGeo(a["url"]!!.jsonPrimitive.content, a["etag"]?.jsonPrimitive?.contentOrNull) }
        }
    }

    /**
     * Fetches a provider geo file. Replacing a held copy shows the update toast; a failed first download reaches the
     * dialog through [watchGeo].
     */
    private fun updateGeo(url: String, etag: String?) {
        val update = runCatching { core.geoFetchedAt(url) }.getOrNull() != null
        val progress = if (!update) null else io.launch {
            _state.update { it.copy(geoToast = GeoToast.Updating(-1)) }
            importer.geo.collect { m ->
                (m[url] as? GeoDl.Running)?.let { r -> _state.update { it.copy(geoToast = GeoToast.Updating(if (r.total > 0) (r.read * 100 / r.total).toInt() else -1)) } }
            }
        }
        // an updated file's rule sets are converted now, not at the next connect
        val ok = runCatching { importer.fetchAsset(url, etag, assetDir) }.logged("assets", url).isSuccess
        progress?.cancel()
        if (ok) {
            val counting = if (!update) null else {
                Log.i("assets", "geo update $url: done")
                _state.update { it.copy(geoToast = GeoToast.Processing(0, -1)) }
                io.launch { importer.processing.collect { p -> p?.let { (d, t) -> _state.update { it.copy(geoToast = GeoToast.Processing(d, t)) } } } }
            }
            importer.convertSrs(null, assetDir)
            counting?.cancel()
            if (update) _state.update { it.copy(geoToast = null) }
        } else if (update) {
            Log.w("assets", "geo update $url failed; the previous file stays in use")
            _state.update { it.copy(geoToast = GeoToast.Failed) }
            io.launch { kotlinx.coroutines.delay(5000); _state.update { if (it.geoToast == GeoToast.Failed) it.copy(geoToast = null) else it } }
        }
    }

    /**
     * A provider geo file's first download that fails (Connect, a closed Add sheet's) opens the dialog, once per
     * failure; the open Add sheet shows its own. A file on the default files is retried quietly.
     */
    private fun watchGeo() = io.launch {
        val shown = mutableSetOf<String>()
        kotlinx.coroutines.flow.combine(importer.geo, importer.geoSheetOpen) { m, open -> m to open }.collect { (m, open) ->
            val failed = m.filterValues { it is GeoDl.Failed }
            shown.retainAll(failed.keys)
            if (open || _state.value.geoFailed != null) return@collect
            val (url, st) = failed.entries.firstOrNull { it.key !in shown } ?: return@collect
            shown += url
            if (runCatching { url in core.geoFallback() }.getOrDefault(true)) return@collect
            // an update that failed keeps the previous file in use: the toast says so, no dialog
            if (runCatching { core.geoFetchedAt(url) }.getOrNull() != null) return@collect
            val provider = _state.value.groups.firstOrNull { g ->
                (g.sub?.get("provider") as? JsonObject)?.get("routing")?.let { it as? JsonObject }?.get("geo_files")?.let { it as? JsonObject }
                    ?.values?.any { (it as? JsonPrimitive)?.contentOrNull == url } == true
            }?.name ?: java.net.URI(url).host.orEmpty()
            val since = runCatching { core.geoFetchedAt(url) }.getOrNull()
            _state.value = _state.value.copy(geoFailed = GeoFailure(url, url.substringAfterLast('/').substringBefore('?'), provider, (st as GeoDl.Failed).why, since))
        }
    }

    /** The GeoUpdateFailed dialog's choices. */
    fun geoRetry() = geoChoice { updateGeo(it, null) }
    fun geoDefault() = geoChoice { core.useDefaultGeo(it); importer.convertSrs(null, assetDir) }
    fun geoDismiss() { _state.value = _state.value.copy(geoFailed = null) }
    private fun geoChoice(f: (String) -> Unit) {
        val g = _state.value.geoFailed ?: return
        _state.value = _state.value.copy(geoFailed = null)
        io.launch { runCatching { f(g.url) }.logged("assets", g.url) }
    }

    private val assetDir get() = java.io.File(app.filesDir, "assets")
    private fun pruneAssets() { runCatching { net.foxynet.foxy.vpn.Geo.prune(core, assetDir) }.logged("assets", "prune") }

    /** Core's `latency_method` setting (`TcpConnect`, `Icmp`, `RealDelay`). */
    fun latencyMethod(): String = runCatching { json.parseToJsonElement(core.settings()).jsonObject["latency_method"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        // Android has no ICMP for proxies: a synced "Icmp" setting runs, and so reads, as real delay
        ?.takeIf { it != "Icmp" } ?: "RealDelay"

    /** Whether the user has picked a latency method in the server sheet once: from then on its button tests at once. */
    fun latencyChosen(): Boolean = app.getSharedPreferences("latency", Context.MODE_PRIVATE).getBoolean("chosen", false)

    /**
     * Tests these servers now, in this order (the server sheet's latency button with the rows it shows, a row swipe,
     * the ping tile): one [ProbeRunner] run; the connected server is measured through the tunnel instead. A [method]
     * picked in the sheet is saved to Settings first. Servers already queued or under test are skipped.
     */
    fun testLatency(servers: List<Server>, method: String? = null) {
        if (method != null) {
            app.getSharedPreferences("latency", Context.MODE_PRIVATE).edit().putBoolean("chosen", true).apply()
            io.launch {
                runCatching { core.saveSettings(JsonObject(json.parseToJsonElement(core.settings()).jsonObject + ("latency_method" to JsonPrimitive(method))).toString()) }
            }
        }
        val busy = _state.value.let { it.queued + it.testing }
        val list = servers.filter { it.id !in busy }
        if (list.isEmpty()) return
        val ids = list.map { it.id }
        _state.update { it.copy(queued = it.queued + ids) }
        val conn = _state.value.session.conn
        val through = list.firstOrNull { conn is Conn.Connected && it.id == conn.server }
        val m = method ?: latencyMethod()
        val job = io.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                if (conn is Conn.Disconnected || conn is Conn.Error) tester.usePhysicalNetwork()
                through?.let { sel ->
                    _state.update { it.copy(queued = it.queued - sel.id, testing = it.testing + sel.id) }
                    val r = runCatching { tester.throughTunnel(sel) }.logged("latency", "server ${sel.id}").getOrNull()
                    _state.update { it.copy(latency = if (r != null) it.latency + (sel.id to r) else it.latency, testing = it.testing - sel.id) }
                }
                runner.run(ids - setOfNotNull(through?.id), m != "TcpConnect",
                    onTesting = { id -> _state.update { it.copy(queued = it.queued - id, testing = it.testing + id) } },
                    onResult = { id, l ->
                        if (l.method != NOT_MEASURABLE && !l.engineFailed) {
                            runCatching { core.reportLatency(id, l.method, l.ms?.toUInt(), System.currentTimeMillis() / 1000) }.logged("latency", "report")
                        }
                        _state.update { it.copy(latency = it.latency + (id to l), queued = it.queued - id, testing = it.testing - id) }
                    })
            } catch (e: kotlinx.coroutines.CancellationException) {
                Log.i("latency", "run of ${ids.size} stopped")
                throw e
            } catch (e: Exception) {
                Log.e("latency", "run of ${ids.size} failed", e)
            } finally {
                _state.update { it.copy(queued = it.queued - ids.toSet(), testing = it.testing - ids.toSet()) }
            }
        }
        runs += job
        job.invokeOnCompletion { runs -= job }
        job.start()
    }

    /**
     * The editor's Test: an unsaved draft measured as a test-all measures a server (real delay on the engine a
     * connect would use, else a TCP connect or ICMP echo), with a second try. Throws `FoxyException.Invalid` for
     * field issues.
     */
    suspend fun testDraft(protocol: String, doc: String, group: Long): Latency {
        val conn = _state.value.session.conn
        if (conn is Conn.Disconnected || conn is Conn.Error) tester.usePhysicalNetwork()
        val draft = object : ProbeIo by tester {
            override fun plan(ids: List<Long>, realDelay: Boolean) = tester.pinned { core.probePlanDraft(protocol, doc, group, realDelay, it) }
        }
        var out: Latency? = null
        ProbeRunner(draft, { Log.i("latency", it) }, { "editor draft ($protocol)" }).run(listOf(0L), true, {}, { _, l -> out = l })
        return out ?: Latency(null, "RealDelay")
    }

    /** Stops every latency run (the sheet's Stop, a connect or a disconnect); results already in stay. */
    fun stopLatency() = runs.toList().forEach { it.cancel() }

    /** The real-delay test URL from Settings. */
    fun latencyUrl(): String = json.parseToJsonElement(core.settings()).jsonObject["latency_url"]?.jsonPrimitive?.content
        ?: "https://www.gstatic.com/generate_204"

    /** Protocol ids core supports (Create manually). */
    /** The protocols this build can connect: core's list without the ones Android can't run ([NOT_ON_ANDROID]). */
    fun protocols(): List<String> = json.parseToJsonElement(core.protocols()).let { e ->
        (e as kotlinx.serialization.json.JsonArray).map { (it as JsonObject)["id"]!!.jsonPrimitive.content }
    } - NOT_ON_ANDROID

    companion object {
        /** PPTP needs raw GRE sockets, which Android refuses to apps (unsupported). */
        val NOT_ON_ANDROID = setOf("pptp")
    }

    /** Shows [locale] at once and saves it (core's `language`), which also answers the first-launch question. */
    fun setLocale(locale: String) {
        _strings.value = Strings.load(locale)
        _state.update { it.copy(askLanguage = false) }
        io.launch {
            runCatching { core.saveSettings(JsonObject(json.parseToJsonElement(core.settings()).jsonObject + ("language" to JsonPrimitive(locale))).toString()) }
        }
    }

    fun reload() {
        val groups = json.decodeFromString<List<Group>>(core.groups())
        val servers = groups.associate { g -> g.id to json.decodeFromString<List<Server>>(core.servers(g.id)) }
        val all = servers.values.flatten()
        val last = json.parseToJsonElement(core.lastTarget()).let { (it as? JsonObject)?.get("Server")?.jsonPrimitive?.longOrNull }
        val sel = all.firstOrNull { it.id == last } ?: _state.value.selected?.let { s -> all.firstOrNull { it.id == s.id } } ?: all.firstOrNull()
        val now = System.currentTimeMillis() / 1000
        val usub = groups.mapNotNull { g ->
            g.sub?.let { sub ->
                val logo = { dark: Boolean -> runCatching { Usub.logo(json.parseToJsonElement(core.logo(g.id, dark))) }.getOrNull() }
                Usub.view(sub, now, core::keyFingerprint, runCatching { json.parseToJsonElement(core.announcement(g.id, now)) }.getOrNull(), logo(false) to logo(true))
                    ?.let { g.id to it }
            }
        }.toMap()
        _state.value = _state.value.copy(groups = groups, servers = servers, selected = sel, loaded = true, usub = usub)
    }

    /** "Log out" (group menu): core forgets the tokens; its DELETE is sent once, best effort. No dialog. */
    fun logout(group: Long) = io.launch {
        runCatching { (json.parseToJsonElement(core.logoutRequest(group)) as? JsonObject)?.let { runCatching { importer.run(it) }.logged("usub", "logout request") } }.logged("usub", "logout")
        reload()
    }

    /** "Provider key changed" › Confirm new key. */
    fun acceptNewKey(group: Long) = io.launch { runCatching { core.acceptNewKey(group, System.currentTimeMillis() / 1000) }.logged("usub", "accept new key"); reload() }

    /** "Moved to host" › Undo. */
    fun undoMove(group: Long) = io.launch { runCatching { core.undoMove(group, System.currentTimeMillis() / 1000) }.logged("usub", "undo move"); reload() }

    /** A server row's long-press › Delete (servers outside a subscription), after its confirm. */
    fun deleteServer(id: Long) = io.launch {
        endSessionUsing(listOf(id))
        runCatching { core.deleteServer(id) }.logged("servers", "delete")
        reload()
    }

    /** A server row's long-press › Move to group, between user groups; a session on it keeps running (same server id). */
    fun moveServer(id: Long, to: Long) = io.launch {
        runCatching { core.moveServer(id, to) }.logged("servers", "move")
        reload()
    }
    /** Ends the session if it runs on one of [ids], before they're deleted. An Error session needs nothing: its service is already gone. */
    fun endSessionUsing(ids: Collection<Long>) {
        val conn = _state.value.session.conn
        val id = (conn as? Conn.Connected)?.server ?: (conn as? Conn.Connecting)?.server ?: return
        if (id in ids) FoxyVpnService.disconnect(app)
    }

    fun dismissAnnouncement(group: Long, id: String) = io.launch { runCatching { core.dismissAnnouncement(group, id) }.logged("usub", "dismiss announcement"); reload() }

    fun select(server: Server) {
        _state.value = _state.value.copy(selected = server)
        net.foxynet.foxy.vpn.FoxyWidget.refresh(app)
        io.launch { core.setLastTarget("""{"Server":${server.id}}""") }
    }

    fun protocolLabel(id: String): String = strings.value.t("protocol-$id").let { if (it == "protocol-$id") id.uppercase() else it }

    private var lastToggle = 0L

    /** Connect / disconnect taps closer than 800 ms apart are dropped: spamming the button raced engine starts and stops. */
    fun toggleAllowed(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastToggle < 800) return false
        lastToggle = now
        return true
    }

    /** Connect needs the VPN consent first: [consent] gets the system intent when Android asks for it. */
    fun connect(ctx: Context, consent: (Intent) -> Unit) {
        val s = _state.value.selected ?: return
        val ask = android.net.VpnService.prepare(ctx)
        if (ask != null) consent(ask) else FoxyVpnService.connect(ctx, """{"Server":${s.id}}""")
    }

    fun connectGranted(ctx: Context) {
        _state.value.selected?.let { FoxyVpnService.connect(ctx, """{"Server":${it.id}}""") }
    }

    fun disconnect(ctx: Context) = FoxyVpnService.disconnect(ctx)

    /** A setting that changes how the session runs (l3_routing, tun_core) applies at once: the service restarts it. */
    fun reconnectIfConnected(ctx: Context) {
        val conn = _state.value.session.conn
        val id = (conn as? Conn.Connected)?.server ?: (conn as? Conn.Connecting)?.server ?: return
        FoxyVpnService.connect(ctx, """{"Server":$id}""")
    }

    fun import(text: String, group: Long = Group.MY_SERVERS): String = core.importText(text, group)

    private fun session(e: String): Session {
        val o = json.parseToJsonElement(e).jsonObject
        val st = o["state"]
        val conn = when {
            st is JsonObject && "Connecting" in st -> Conn.Connecting(st["Connecting"]!!.jsonObject["server"]!!.jsonPrimitive.longOrNull ?: 0)
            st is JsonObject && "Connected" in st -> Conn.Connected(
                st["Connected"]!!.jsonObject["server"]!!.jsonPrimitive.longOrNull ?: 0, o["connected_ms"]?.jsonPrimitive?.longOrNull)
            st is JsonObject && "Error" in st -> st["Error"]!!.jsonObject["diagnosis"]!!.jsonObject.let {
                Conn.Error(it["message"]?.jsonPrimitive?.content ?: "", it["server"]?.jsonPrimitive?.longOrNull)
            }
            else -> Conn.Disconnected
        }
        val notices = (o["notices"] as? kotlinx.serialization.json.JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
        return Session(conn, o["up_bytes"]?.jsonPrimitive?.longOrNull ?: 0, o["down_bytes"]?.jsonPrimitive?.longOrNull ?: 0, notices,
            o["traffic_mode"]?.jsonPrimitive?.contentOrNull)
    }
}

/** This phone's IPv4 address on Wi-Fi or Ethernet (what LAN clients dial), not the VPN's. */
fun lanIp(ctx: android.content.Context): String? {
    val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
    // the VPN network reports its underlying Wi-Fi transport too, so it's skipped by NOT_VPN; cellular has no LAN
    @Suppress("DEPRECATION")
    val n = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.run {
        hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            (hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))
    } == true } ?: return null
    return cm.getLinkProperties(n)?.linkAddresses?.map { it.address }?.firstOrNull { it is java.net.Inet4Address }?.hostAddress
}
