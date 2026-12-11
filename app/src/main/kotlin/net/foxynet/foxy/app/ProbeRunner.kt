package net.foxynet.foxy.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.coroutines.coroutineContext

/** One server of a probe group (core's `ProbeTarget`): [method] null = nothing can measure it. */
data class ProbeTarget(val id: Long, val method: String?, val tag: String?, val config: String?, val host: String, val port: Int, val note: String?, val hosts: List<String> = emptyList())

/** A group of a probe run (core's `ProbeGroup`): `SingBox`, `Xray` (one instance, [config]), `AmneziaWg`, `Direct`. */
data class ProbeGroup(val engine: String, val config: String?, val servers: List<ProbeTarget>)

/** core's `probe_plan` JSON. */
fun parsePlan(text: String): List<ProbeGroup> = Json.parseToJsonElement(text).jsonArray.map { g ->
    val o = g.jsonObject
    fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    ProbeGroup(o.str("engine")!!, o.str("config"), (o["servers"] as JsonArray).map { e ->
        val t = e.jsonObject
        ProbeTarget(t["id"]!!.jsonPrimitive.longOrNull!!, t.str("method"), t.str("tag"), t.str("config"), t.str("host").orEmpty(), t["port"]?.jsonPrimitive?.intOrNull ?: 0, t.str("note"),
            (t["hosts"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty())
    })
}

/** An engine group's batch (Engines.measureBatch): its events as JSON objects. */
interface ProbeBatch {
    /** The next event, waiting up to [waitMs]; null when none came. */
    fun next(waitMs: Int): JsonObject?
    fun cancel()
}

/** What [ProbeRunner] runs on: core's plan, the engines, the network. Blocking calls; the runner moves them off the main thread. */
interface ProbeIo {
    fun plan(ids: List<Long>, realDelay: Boolean): List<ProbeGroup>
    fun batch(group: ProbeGroup, concurrency: Int, label: String): ProbeBatch
    /** Real delay through AmneziaWG; throws with the reason. */
    fun awg(t: ProbeTarget): Long
    /** A TCP connect ([ProbeTarget.method] `TcpConnect`) or ICMP echo (`Icmp`); null = no answer. */
    fun direct(t: ProbeTarget): Long?
}

/**
 * A latency run ("test all", or a list of one): core's plan groups servers by engine in list order and the groups
 * run one at a time, each engine handed its whole list (sing-box and Xray probe 10 at a time in one instance,
 * AmneziaWG 4 devices, TCP / ICMP 8). An engine that isn't up after [startMs] fails its whole group ("engine
 * failed"). Then the failures get a second pass, 3 at a time, whose results aren't marked. Cancelling the
 * coroutine stops it; nothing lands after that.
 */
class ProbeRunner(
    private val io: ProbeIo,
    private val log: (String) -> Unit,
    private val label: (Long) -> String,
    private val startMs: Long = 20_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** [onTesting]: a server's probe started; [onResult]: its result (a failed engine: [Latency.engineFailed]). */
    suspend fun run(ids: List<Long>, realDelay: Boolean, onTesting: (Long) -> Unit, onResult: (Long, Latency) -> Unit) = withContext(Dispatchers.IO) {
        val results = java.util.concurrent.ConcurrentHashMap<Long, Latency>() // Direct and AWG groups record in parallel
        val record = { id: Long, l: Latency -> results[id] = l; onResult(id, l) }
        for (g in io.plan(ids, realDelay)) group(g, false, realDelay, onTesting, record)
        val again = ids.filter { results[it]?.let { r -> r.ms == null && r.method != NOT_MEASURABLE } == true }
        if (again.isNotEmpty()) {
            log("second pass: ${again.size} servers")
            for (g in io.plan(again, realDelay)) group(g, true, realDelay, onTesting, record)
        }
    }

    private suspend fun group(g: ProbeGroup, retry: Boolean, realDelay: Boolean, onTesting: (Long) -> Unit, onResult: (Long, Latency) -> Unit) {
        coroutineContext.ensureActive()
        val t0 = now()
        val what = "${g.engine} group of ${g.servers.size}" + if (retry) " (retry)" else ""
        log("$what: starting")
        val report = { t: ProbeTarget, l: Latency, how: String ->
            log("${label(t.id)}: ${g.engine} ${l.method} ${when { l.engineFailed -> "engine failed"; l.ms != null -> "${l.ms} ms"; l.method == NOT_MEASURABLE -> "not measurable"; else -> "timeout" }}$how" + if (retry) " (retry)" else "")
            onResult(t.id, l)
        }
        when (g.engine) {
            "SingBox", "Xray" -> if (!engine(g, if (retry) 3 else 10, what, onTesting, report)) {
                // the instance refused the config: one bad server mustn't fail the rest, so each gets its own
                log("$what: engine refused the group; one instance per server")
                for (t in g.servers) for (one in io.plan(listOf(t.id), realDelay)) group(one, retry, realDelay, onTesting, onResult)
            }
            else -> coroutineScope {
                val limit = Semaphore(if (retry) 3 else if (g.engine == "AmneziaWg") 4 else 8)
                g.servers.map { t ->
                    async {
                        limit.withPermit {
                            coroutineContext.ensureActive()
                            onTesting(t.id)
                            val (l, why) = when {
                                g.engine == "AmneziaWg" -> runCatching { io.awg(t) }.fold({ Latency(it, "RealDelay") to "" }, { Latency(null, "RealDelay") to ": ${it.message}" })
                                t.method == null -> Latency(null, NOT_MEASURABLE) to (t.note?.let { ": $it" } ?: "")
                                else -> Latency(io.direct(t), t.method) to (t.note?.let { " (no real-delay probe: $it)" } ?: "")
                            }
                            coroutineContext.ensureActive()
                            report(t, l, why)
                        }
                    }
                }.awaitAll()
            }
        }
        log("$what: done in ${now() - t0} ms")
    }

    /**
     * One instance for the group: the start watchdog, then results as they land. False when the engine refused to
     * start a group of several (nothing reported yet): the caller splits it.
     */
    private suspend fun engine(g: ProbeGroup, concurrency: Int, what: String, onTesting: (Long) -> Unit, report: (ProbeTarget, Latency, String) -> Unit): Boolean {
        val byTag = g.servers.associateBy { it.tag }
        val failAll = { why: String -> for (t in g.servers) report(t, Latency(null, "RealDelay", engineFailed = true), ": $why") }
        val b = io.batch(g, concurrency, what)
        val t0 = now()
        val left = byTag.keys.toMutableSet()
        try {
            var started = false
            while (true) {
                coroutineContext.ensureActive()
                if (!started && now() - t0 > startMs) {
                    // a hung start can't be killed: the engine closes it when it returns
                    log("$what: engine not up after $startMs ms")
                    failAll("not up after ${startMs / 1000} s")
                    return true
                }
                val e = b.next(250) ?: continue
                fun str(k: String) = e[k]?.jsonPrimitive?.contentOrNull
                when {
                    e.containsKey("done") -> break
                    e.containsKey("started") -> {
                        if (str("started") != "true") {
                            log("$what: engine failed: ${str("error")}")
                            if (g.servers.size > 1) return false
                            failAll(str("error").orEmpty())
                            return true
                        }
                        started = true
                        log("$what: engine up in ${now() - t0} ms")
                    }
                    e.containsKey("begin") -> byTag[str("tag")]?.let { onTesting(it.id) }
                    else -> byTag[str("tag")]?.let { t ->
                        left -= t.tag
                        val ms = e["ms"]?.jsonPrimitive?.longOrNull
                        report(t, Latency(ms, "RealDelay"), str("error")?.let { ": $it" } ?: "")
                    }
                }
            }
            // a tag the engine never answered for (it shouldn't happen) reads as a timeout, not as still testing
            for (t in g.servers.filter { it.tag in left }) report(t, Latency(null, "RealDelay"), ": no result")
            return true
        } finally {
            b.cancel()
        }
    }
}
