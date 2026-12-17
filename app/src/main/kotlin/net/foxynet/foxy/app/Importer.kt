package net.foxynet.foxy.app

import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.foxynet.foxy.Log
import net.foxynet.foxy.logged
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import uniffi.foxy.FoxyCore
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** One server of an Add preview. */
data class PreviewServer(val name: String, val protocol: String, val country: String?, val addr: String = "")

sealed interface Preview {
    data object Empty : Preview
    data object NotRecognised : Preview
    data class Servers(val servers: List<PreviewServer>, val format: String) : Preview
    data class Subscription(
        val url: String, val title: String, val host: String, val servers: List<PreviewServer>, val protocols: List<String>,
        val dataLeft: Long?, val expiresDays: Long?, val updateHours: Long?,
        /** A `usub://import` link's key (only a body it signed is accepted) and its fingerprint. */
        val key: String? = null, val fingerprint: String? = null,
        /** The provider geo file URLs its routing names (downloaded from the preview on). */
        val geo: List<String> = emptyList(),
    ) : Preview
}

/** A fetched HTTP response (what core reads back). */
private const val TAG = "import"

/** [Importer.processing] before the conversion starts. */
val WAITING = 0 to -1

class Fetched(val status: Int, val headers: List<Pair<String, String>>, val body: ByteArray) {
    val headersJson: String get() = buildJsonArray { headers.forEach { (k, v) -> add(buildJsonArray { add(k); add(v) }) } }.toString()
}

/**
 * The Add flow's I/O around core: subscription URLs are fetched
 * once with core's request (https only, its UA and size cap) and the same response is previewed and stored.
 */
class Importer(private val core: FoxyCore) {
    private var last: Pair<String, Fetched>? = null

    fun isUrl(text: String) = text.startsWith("https://") || (text.startsWith("http://") && text.none { it.isWhitespace() })

    /** core's `DeepLink` for [text], or null. */
    fun deepLink(text: String): JsonObject? = runCatching { json.parseToJsonElement(core.deepLink(text.trim())) as? JsonObject }.getOrNull()

    /** A `usub://import` link as (subscription URL, key, name); null for anything else. */
    private fun usubImport(t: String): Triple<String, String?, String?>? {
        if (!t.startsWith("usub://", ignoreCase = true)) return null
        val d = deepLink(t)?.takeIf { it["login"]?.jsonPrimitive?.booleanOrNull != true } ?: return null
        return Triple(d["url"]!!.jsonPrimitive.content, d["key"]?.jsonPrimitive?.contentOrNull, d["name"]?.jsonPrimitive?.contentOrNull)
    }

    /** Runs on an IO thread. */
    fun preview(text: String): Preview {
        val t = text.trim()
        if (t.isEmpty()) return Preview.Empty
        val link = usubImport(t)
        if (link != null || isUrl(t)) {
            val url = link?.first ?: t
            val key = link?.second
            val r = fetch(url)
            val o = json.parseToJsonElement(core.previewSubscriptionKeyed(r.status.toUShort(), r.headersJson, r.body, key)).jsonObject
            val meta = o["meta"] as? JsonObject
            val host = Usub.host(url)
            fun n(k: String) = meta?.get(k)?.jsonPrimitive?.longOrNull
            val total = n("total")?.takeIf { it > 0 }
            val servers = servers(o)
            return Preview.Subscription(
                url, meta?.get("title")?.jsonPrimitive?.contentOrNull ?: link?.third ?: host, host, servers,
                servers.map { it.protocol }.distinct(),
                total?.let { (it - (n("upload") ?: 0) - (n("download") ?: 0)).coerceAtLeast(0) },
                (meta?.get("expire") as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.let { ((it - System.currentTimeMillis() / 1000) / 86_400).coerceAtLeast(0) },
                n("update_interval_hours"),
                key, key?.let { core.keyFingerprint(it) },
                ((o["routing"] as? JsonObject)?.get("geo_files") as? JsonObject)?.values
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.distinct().orEmpty(),
            )
        }
        return runCatching { json.parseToJsonElement(core.previewImport(t)).jsonObject }.fold(
            { o -> servers(o).takeIf { it.isNotEmpty() }?.let { Preview.Servers(it, o["format"]?.toString().orEmpty()) } ?: Preview.NotRecognised },
            { Preview.NotRecognised },
        )
    }

    /** Stores what [preview] found; returns the group id the servers went into. */
    fun add(text: String, name: String?, intervalHours: Int?, group: Long = Group.MY_SERVERS): Long {
        val t = text.trim()
        val link = usubImport(t)
        if (link != null || isUrl(t)) {
            val url = link?.first ?: t
            val r = fetch(url)
            val title = (preview(t) as? Preview.Subscription)?.title ?: Usub.host(url).ifEmpty { "Subscription" }
            val id = core.addSubscriptionKeyed(url, name?.trim()?.takeIf { it.isNotEmpty() } ?: title, r.status.toUShort(), r.headersJson, r.body, System.currentTimeMillis() / 1000, link?.second)
            if (intervalHours != null) core.setSubscriptionInterval(id, intervalHours.toUInt())
            fetchLogos(id)
            last = null
            return id
        }
        core.importText(t, group)
        return group
    }

    private fun servers(o: JsonObject): List<PreviewServer> = (o["servers"] as? JsonArray).orEmpty().map {
        val s = it.jsonObject
        val d = s["data"] as? JsonObject
        val h = d?.let { (it["host"] ?: it["server"] ?: it["address"])?.jsonPrimitive?.content }
        val port = d?.get("port")?.jsonPrimitive?.content
        PreviewServer(s["name"]?.jsonPrimitive?.content.orEmpty(), s["protocol"]?.jsonPrimitive?.content.orEmpty(),
            s["country"]?.jsonPrimitive?.content?.takeIf { c -> c != "null" }, listOfNotNull(h, port).joinToString(":"))
    }

    /** Core's `HttpRequest` run with HttpsURLConnection (through the tunnel when one is up: "Current"). */
    private fun fetch(url: String): Fetched {
        last?.let { (u, r) -> if (u == url) return r }
        return run(json.parseToJsonElement(core.subscriptionRequest(url)).jsonObject).also { last = url to it }
    }

    /**
     * Downloads a provider geo file with core's request, has core check it, writes it to [dir] (the engines' asset
     * folder) and registers it, in that order. A 304 only marks it fresh. Throws.
     */
    fun fetchAsset(url: String, etag: String?, dir: File) {
        try {
            fetchAssetLocked(url, etag, dir)
            geo.update { it + (url to GeoDl.Done) }
        } catch (e: Exception) {
            Log.w(TAG, "geo $url: $e")
            geo.update { it + (url to GeoDl.Failed((e as? uniffi.foxy.FoxyException.Core)?.detail ?: e.message ?: e.javaClass.simpleName)) }
            throw e
        }
    }

    /** Provider geo file downloads the UI shows (the Add sheet's card), by URL; absent = not started. */
    val geo = kotlinx.coroutines.flow.MutableStateFlow<Map<String, GeoDl>>(emptyMap())
    /** The Add sheet is showing its downloads (it shows failures itself). */
    val geoSheetOpen = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** Downloads [urls] one after another in the background (closing the sheet doesn't stop it). */
    fun downloadGeo(urls: List<String>, dir: File) {
        geo.update { m -> m + urls.filter { m[it] !is GeoDl.Running }.associateWith { GeoDl.Waiting } }
        processing.value = WAITING
        bg.launch { for (u in urls) runCatching { fetchAsset(u, null, dir) }.logged(TAG, "geo $u"); convertSrs(null, dir) }
    }

    /**
     * Converting the `.srs` rule sets after geo files arrived (the Add sheet's "Processing…" bar): (done, total),
     * [WAITING] before it starts; null when idle. The sheet closes only once it is idle again.
     */
    val processing = kotlinx.coroutines.flow.MutableStateFlow<Pair<Int, Int>?>(null)
    private val srsLock = Any()

    /** Converts the rule sets [group]'s routing (every group when null) needs, then marks [processing] idle. */
    fun convertSrs(group: Long?, dir: File) = synchronized(srsLock) {
        try {
            net.foxynet.foxy.vpn.Geo.convert(core, dir, group) { done, total -> processing.value = done to total }
        } catch (e: Exception) {
            Log.w(TAG, "rule sets: $e") // made at connect instead
        } finally {
            processing.value = null
        }
    }

    /**
     * Starts downloading a previewed subscription's provider geo files into [cache] (core takes a file only once a
     * subscription names it: [commitGeo] registers them after Add). Cancels the prefetches of other URLs (the
     * preview changed). Returns the URLs it handles: the ones not downloaded already.
     */
    fun prefetchGeo(urls: List<String>, cache: File): List<String> {
        cancelPrefetch(cache, keep = urls)
        val todo = urls.filter { runCatching { core.geoFetchedAt(it) }.getOrNull() == null }
        for (u in todo) {
            if (prefetch[u]?.isActive == true || geo.value[u] is GeoDl.Fetched) continue
            geo.update { it + (u to GeoDl.Waiting) }
            prefetch[u] = bg.launch {
                val f = tmp(u, cache)
                runCatching {
                    geo.update { it + (u to GeoDl.Running(0, -1)) }
                    var shown = 0L
                    val r = run(json.parseToJsonElement(core.assetRequest(u, null)).jsonObject) { read, total ->
                        if (read - shown >= 64 * 1024 || read == total) { shown = read; geo.update { it + (u to GeoDl.Running(read, total)) } }
                    }
                    check(r.status in 200..299) { "HTTP ${r.status}" } // not "Done" for an error page: core would reject it after Add
                    f.parentFile?.mkdirs()
                    f.writeBytes(r.body)
                    prefetched[u] = r.status to r.headersJson
                }.fold(
                    { if (prefetch.containsKey(u)) geo.update { it + (u to GeoDl.Fetched) } else f.delete() },
                    { e -> Log.w(TAG, "geo prefetch $u: $e"); if (prefetch.containsKey(u)) geo.update { it + (u to GeoDl.Failed(e.message ?: e.javaClass.simpleName)) } },
                )
            }
        }
        return todo
    }

    /** After Add: core checks and registers each prefetched file (waiting for one still downloading), then converts the rule sets [group] needs. */
    fun commitGeo(group: Long, urls: List<String>, cache: File, dir: File) {
        processing.value = WAITING // before any file shows Done: the sheet waits for the conversion too
        bg.launch {
            for (u in urls) {
                prefetch[u]?.join() // before removing it: a removed prefetch counts as cancelled
                prefetch.remove(u)
                val f = tmp(u, cache)
                val meta = prefetched.remove(u)
                runCatching {
                    if (meta != null && f.exists()) {
                        val body = f.readBytes()
                        val v = core.verifyAsset(u, meta.first.toUShort(), meta.second, body, System.currentTimeMillis() / 1000)
                        if (v != null) {
                            val o = json.parseToJsonElement(v).jsonObject
                            File(dir.also { it.mkdirs() }, o["file"]!!.jsonPrimitive.content).writeBytes(body)
                            core.registerAsset(o["record"].toString())
                        }
                        geo.update { it + (u to GeoDl.Done) }
                    } else if (geo.value[u] !is GeoDl.Failed) fetchAsset(u, null, dir) // never prefetched
                }.onFailure { e -> Log.w(TAG, "geo $u: $e"); geo.update { it + (u to GeoDl.Failed((e as? uniffi.foxy.FoxyException.Core)?.detail ?: e.message ?: e.javaClass.simpleName)) } }
                f.delete()
            }
            net.foxynet.foxy.vpn.Geo.prune(core, dir)
            convertSrs(group, dir)
        }
    }

    /** The sheet closed without Add (or the preview changed): stops the prefetches and deletes their files. */
    fun cancelPrefetch(cache: File, keep: List<String> = emptyList()) {
        for (u in prefetch.keys.filter { it !in keep } + prefetched.keys.filter { it !in keep }) {
            prefetch.remove(u)?.cancel()
            prefetched.remove(u)
            tmp(u, cache).delete()
            geo.update { it - u }
        }
    }

    private val prefetch = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val prefetched = java.util.concurrent.ConcurrentHashMap<String, Pair<Int, String>>()
    private fun tmp(url: String, cache: File) =
        File(cache, "geo-prefetch/" + java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })

    /** The new subscription [group]'s provider geo files still to download. */
    fun pendingGeo(group: Long): List<String> = core.pendingGeo(group)

    /** "Use default files" for downloads that failed: Connect reads the bundled files until one works. */
    fun useDefaultGeo(urls: List<String>, dir: File) {
        processing.value = WAITING
        urls.forEach(core::useDefaultGeo)
        geo.update { it + urls.associateWith { GeoDl.Done } }
        convertSrs(null, dir) // the bundled file's rule sets
    }

    private fun fetchAssetLocked(url: String, etag: String?, dir: File) {
        val asked = System.currentTimeMillis()
        // one download per URL at a time: the app-open update and a Connect can ask for the same file together
        synchronized(assetLocks.getOrPut(url) { Any() }) {
            if ((assetDone[url] ?: 0) >= asked) return // fetched by the other caller while this one waited
            fetchAssetNow(url, etag, dir)
            assetDone[url] = System.currentTimeMillis()
        }
        net.foxynet.foxy.vpn.Geo.prune(core, dir)
    }

    private val assetLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val assetDone = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun fetchAssetNow(url: String, etag: String?, dir: File) {
        geo.update { it + (url to GeoDl.Running(0, -1)) }
        var shown = 0L
        val r = run(json.parseToJsonElement(core.assetRequest(url, etag)).jsonObject) { read, total ->
            if (read - shown >= 64 * 1024 || read == total) { shown = read; geo.update { it + (url to GeoDl.Running(read, total)) } }
        }
        val v = core.verifyAsset(url, r.status.toUShort(), r.headersJson, r.body, System.currentTimeMillis() / 1000) ?: return
        val o = json.parseToJsonElement(v).jsonObject
        File(dir.also { it.mkdirs() }, o["file"]!!.jsonPrimitive.content).writeBytes(r.body)
        core.registerAsset(o["record"].toString())
    }

    /**
     * Runs one `IoSpec::FetchSubscription` (Update now, or what `due()` returned) and reports it to core.
     * Limitation: "Fetch through" Direct/Server isn't honoured on Android yet; the fetch uses the current route.
     */
    fun refresh(spec: JsonObject) {
        // a login subscription may need a new access token first (USUB §10.6), then the fetch
        spec["RefreshToken"]?.jsonObject?.let { rt ->
            val group = rt["group"]!!.jsonPrimitive.long
            val now = System.currentTimeMillis() / 1000
            runCatching { run(rt["request"]!!.jsonObject) }.fold(
                { r -> runCatching { core.reportToken(group, r.status.toUShort(), r.headersJson, r.body, null, now) }.logged(TAG, "token of group $group").getOrThrow() },
                { e -> core.reportToken(group, 0u, "[]", ByteArray(0), e.message ?: "token request failed", now) },
            )
            val next = json.parseToJsonElement(core.refreshSubscription(group, now)).jsonObject
            if (next["FetchSubscription"] != null) refresh(next)
            return
        }
        val fs = spec["FetchSubscription"]?.jsonObject ?: return
        val group = fs["group"]!!.jsonPrimitive.long
        val now = System.currentTimeMillis() / 1000
        runCatching { run(fs["request"]!!.jsonObject) }.fold(
            { r -> runCatching { core.reportSubscription(group, r.status.toUShort(), r.headersJson, r.body, null, now) }.logged(TAG, "subscription of group $group").getOrThrow() },
            { e -> core.reportSubscription(group, 0u, "[]", ByteArray(0), e.message ?: "fetch failed", now) },
        )
        fetchLogos(group)
    }

    /**
     * Right after a refresh (or an add, or a login): the provider's logo or favicon (USUB §4.9), best effort. Core
     * hands out what is due once; a failed logo makes it ask for the favicon in the same refresh, hence a few rounds.
     */
    fun fetchLogos(group: Long) {
        repeat(3) {
            val reqs = runCatching { json.parseToJsonElement(core.logoRequests(group, System.currentTimeMillis() / 1000)).jsonArray }.getOrNull()
            if (reqs.isNullOrEmpty()) return
            for (r in reqs) {
                val o = r.jsonObject
                val kind = o["kind"]!!.jsonPrimitive.content
                val now = System.currentTimeMillis() / 1000
                runCatching { run(o["request"]!!.jsonObject) }.fold(
                    { f -> runCatching { core.reportLogo(group, kind, f.status.toUShort(), f.headersJson, f.body, null, now) }.logged(TAG, "logo of group $group") },
                    { e -> runCatching { core.reportLogo(group, kind, 0u, "[]", ByteArray(0), e.message ?: "fetch failed", now) } },
                )
            }
        }
    }

    /** The `.sig` file: same headers minus If-None-Match, no cache, no redirects, at most 512 bytes; null = unsigned. */
    private fun fetchSig(req: JsonObject, url: String): String? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        val timeout = req["timeout_ms"]?.jsonPrimitive?.int ?: 15_000
        c.connectTimeout = timeout; c.readTimeout = timeout
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", req["user_agent"]!!.jsonPrimitive.content)
        c.setRequestProperty("Cache-Control", "no-cache")
        req["headers"]?.jsonArray?.forEach { h -> h.jsonArray.let { if (!it[0].jsonPrimitive.content.equals("if-none-match", true)) c.setRequestProperty(it[0].jsonPrimitive.content, it[1].jsonPrimitive.content) } }
        try {
            if (c.responseCode !in 200..299) return@runCatching null
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(513)
                while (out.size() <= 512) {
                    val n = input.read(buf, 0, 513 - out.size())
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            if (out.size() > 512) null else out.toString(Charsets.UTF_8.name())
        } finally {
            c.disconnect()
        }
    }.getOrNull()

    /** Runs core's `HttpRequest` (subscriptions, login, logout). */
    fun run(req: JsonObject, progress: ((read: Long, total: Long) -> Unit)? = null): Fetched {
        val what = (req["method"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: "GET") + " " + req["url"]?.jsonPrimitive?.contentOrNull
        val t = System.currentTimeMillis()
        return try {
            fetch(req, progress).also { Log.i(TAG, "$what: ${it.status}, ${it.body.size} bytes in ${System.currentTimeMillis() - t} ms") }
        } catch (e: Exception) {
            Log.w(TAG, "$what: failed after ${System.currentTimeMillis() - t} ms: $e")
            throw e
        }
    }

    private fun fetch(req: JsonObject, progress: ((read: Long, total: Long) -> Unit)?): Fetched {
        val c = URL(req["url"]!!.jsonPrimitive.content).openConnection() as HttpURLConnection
        val timeout = req["timeout_ms"]?.jsonPrimitive?.int ?: 15_000
        c.connectTimeout = timeout; c.readTimeout = timeout
        // login requests and login subscriptions follow no redirect (USUB §8.8)
        c.instanceFollowRedirects = req["no_redirects"]?.jsonPrimitive?.booleanOrNull != true
        c.setRequestProperty("User-Agent", req["user_agent"]!!.jsonPrimitive.content)
        val method = req["method"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: "GET"
        c.requestMethod = method
        req["headers"]?.jsonArray?.forEach { h -> h.jsonArray.let { c.setRequestProperty(it[0].jsonPrimitive.content, it[1].jsonPrimitive.content) } }
        val max = req["max_bytes"]?.jsonPrimitive?.long ?: (8L shl 20)
        req["body"]?.jsonPrimitive?.contentOrNull?.let { b ->
            c.doOutput = true
            c.outputStream.use { it.write(b.toByteArray()) }
        }
        try {
            val status = c.responseCode
            // core reads every status (USUB §6.9: 401, 404, 5xx…); an error body is read from errorStream
            val out = ByteArrayOutputStream()
            (if (status >= 400) c.errorStream else if (status == 304) null else c.inputStream)?.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > max) error("the response is larger than ${max / 1024} KB")
                    progress?.invoke(out.size().toLong(), c.contentLengthLong)
                }
            }
            var headers = c.headerFields.filterKeys { it != null }.flatMap { (k, vs) -> vs.map { k to it } }
            // USUB §8.2: a signed body without the header has its signature in a `.sig` file next to it
            val sigUrl = req["signature_file"]?.jsonPrimitive?.contentOrNull
            if (sigUrl != null && status == 200 && headers.none { it.first.equals("usub-signature", ignoreCase = true) }) {
                fetchSig(req, sigUrl)?.let { headers = headers + ("x-foxy-usub-sig-file" to it) }
            }
            return Fetched(status, headers, out.toByteArray())
        } finally {
            c.disconnect()
        }
    }
}

/** One provider geo file download, as the Add sheet shows it. `total` is -1 when the server sent no length. */
sealed interface GeoDl {
    data object Waiting : GeoDl
    data class Running(val read: Long, val total: Long) : GeoDl
    /** Downloaded before Add, registered by [Importer.commitGeo]. */
    data object Fetched : GeoDl
    data object Done : GeoDl
    data class Failed(val why: String) : GeoDl
}
