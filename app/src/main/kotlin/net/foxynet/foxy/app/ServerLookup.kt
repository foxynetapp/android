package net.foxynet.foxy.app

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.foxynet.foxy.Log
import uniffi.foxy.FoxyCore
import uniffi.foxy.dohAnswers
import uniffi.foxy.dohQuery
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Server host names to addresses by Settings › Server address lookup (core's `resolver` contract), for a connect
 * and a latency test alike: System asks the physical network's DNS; Encrypted asks the DoH address over that
 * network first and falls back to System, saying so. Never through the tunnel: everything goes over [net].
 */
object ServerLookup {
    /** core's `resolver::DOH_TIMEOUT_MS`: A and AAAA ask in parallel, connect and read sharing it. */
    private const val DOH_MS = 1_500
    private const val TAG = "dns"

    /** [ips]: each host's addresses, empty when it didn't resolve; [fellBack]: DoH failed and System answered. */
    class Answers(val ips: Map<String, List<String>>, val fellBack: Boolean)

    /**
     * Blocks: hosts in parallel, DoH up to [DOH_MS] each, then the system's own lookup timeout (a blocking lookup
     * can't be cut short, and a late answer still beats none). IP literals are left out (nothing to resolve).
     */
    fun resolve(core: FoxyCore, net: Network?, hosts: Collection<String>): Answers {
        val r = runCatching { Json.parseToJsonElement(core.settings()).jsonObject["server_resolver"]!!.jsonObject }.getOrNull()
        val url = r?.get("url")?.jsonPrimitive?.content?.takeIf { r["mode"]?.jsonPrimitive?.content == "Encrypted" }
        val fell = AtomicBoolean(false)
        val names = hosts.distinct().filter { it.isNotEmpty() && !isLiteral(it) }
        val ips = runBlocking(Dispatchers.IO) {
            names.map { h ->
                async {
                    h to (url?.let { doh(net, it, h) } ?: run { if (url != null) fell.set(true); system(net, h) })
                }
            }.awaitAll().toMap()
        }
        if (fell.get()) Log.w(TAG, "encrypted lookup failed; used the system DNS")
        return Answers(ips, fell.get())
    }

    private fun system(net: Network?, host: String): List<String> =
        runCatching { (net ?: return emptyList()).getAllByName(host).mapNotNull { it.hostAddress } }
            .onFailure { Log.w(TAG, "$host: ${it.message}") }.getOrDefault(emptyList())

    /** A and AAAA over DoH; null when the resolver didn't answer either (then System is asked). */
    private suspend fun doh(net: Network?, url: String, host: String): List<String>? = coroutineScope {
        // without the physical network the default one may be the tunnel: no DoH (System then has no network either)
        if (net == null) return@coroutineScope null
        val answers = listOf(false, true).map { v6 -> async {
            runCatching {
                val q = dohQuery(host, v6) ?: return@async null
                val c = net.openConnection(URL(url)) as HttpURLConnection
                c.connectTimeout = DOH_MS / 2; c.readTimeout = DOH_MS / 2; c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("content-type", "application/dns-message")
                c.setRequestProperty("accept", "application/dns-message")
                c.outputStream.use { it.write(q) }
                if (c.responseCode != 200) null else dohAnswers(c.inputStream.use { it.readBytes() })
            }.onFailure { Log.w(TAG, "doh $host: ${it.message}") }.getOrNull()
        } }.awaitAll()
        if (answers.all { it == null }) null else answers.flatMap { it.orEmpty() }
    }

    private fun isLiteral(h: String) = h.contains(':') || h.all { it.isDigit() || it == '.' }
}
