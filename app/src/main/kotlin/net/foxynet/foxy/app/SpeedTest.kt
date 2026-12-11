package net.foxynet.foxy.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import net.foxynet.foxy.Log
import net.foxynet.foxy.logged
import uniffi.foxy.FoxyCore
import uniffi.foxy.speedSummarise
import java.net.HttpURLConnection
import java.net.URL

enum class SpeedPhase { Ping, Down, Up }

data class SpeedResult(val pingMs: Long?, val jitterMs: Long?, val downBps: Long?, val upBps: Long?)

/**
 * Core's speed-test plan run with HttpURLConnection: latency GETs, then
 * download and upload ladders that step up while a request takes under `ramp_ms`, each phase within its budget,
 * a running request cut at the budget and counted with its partial bytes. User-triggered only; the caller
 * cancels it when the screen goes away (battery). Through the tunnel when connected.
 */
private const val TAG = "speed"

class SpeedTest(private val core: FoxyCore) {
    /** Core's latency sample count and per-phase budget (ms), for the card's progress bar. */
    fun limits(): Pair<Int, Long> {
        val plan = json.parseToJsonElement(core.speedTestPlan()).jsonObject
        return plan["latency_samples"]!!.jsonPrimitive.int to plan["phase_budget_ms"]!!.jsonPrimitive.long
    }

    suspend fun run(progress: (SpeedPhase, Long) -> Unit): SpeedResult {
        val plan = json.parseToJsonElement(core.speedTestPlan()).jsonObject
        // a cancel (disconnect, server switch, screen gone) also cuts the transfer in flight, not only the next one
        val job = currentCoroutineContext()[kotlinx.coroutines.Job]
        fun request(url: String, upload: Long?, ua: String, timeout: Int, deadline: Long) = request(url, upload, ua, timeout, deadline) { job?.isActive != false }
        val target = plan["targets"]!!.jsonArray.first().jsonObject
        val ua = plan["user_agent"]!!.jsonPrimitive.content
        val timeout = plan["request_timeout_ms"]!!.jsonPrimitive.int
        val budget = plan["phase_budget_ms"]!!.jsonPrimitive.long
        val ramp = plan["ramp_ms"]!!.jsonPrimitive.long
        fun down(bytes: Long) = target["down_url"]!!.jsonPrimitive.content.replace("{bytes}", bytes.toString())
        val rtt = mutableListOf<Long>()
        repeat(plan["latency_samples"]!!.jsonPrimitive.int) {
            currentCoroutineContext().ensureActive()
            val t = System.nanoTime()
            if (runCatching { request(down(0), null, ua, timeout, Long.MAX_VALUE) }.logged(TAG, "ping").isSuccess) rtt += (System.nanoTime() - t) / 1_000_000
            progress(SpeedPhase.Ping, rtt.lastOrNull() ?: 0)
        }
        suspend fun ladder(phase: SpeedPhase, sizes: List<Long>, one: (Long, Long) -> Long): List<Pair<Long, Long>> {
            val out = mutableListOf<Pair<Long, Long>>()
            val start = System.currentTimeMillis()
            var i = 0
            while (i < sizes.size) {
                currentCoroutineContext().ensureActive()
                val left = budget - (System.currentTimeMillis() - start)
                if (left <= 0) break
                val t = System.currentTimeMillis()
                val bytes = runCatching { one(sizes[i], start + budget) }.logged(TAG, "$phase ${sizes[i]} bytes").getOrDefault(0L)
                val ms = System.currentTimeMillis() - t
                if (bytes > 0) { out += bytes to ms; progress(phase, bytes * 1000 / ms.coerceAtLeast(1)) }
                // step up while a request is quick; otherwise repeat this size until the phase budget runs out
                if (ms < ramp && i < sizes.lastIndex) i++
            }
            return out
        }
        val downs = ladder(SpeedPhase.Down, plan["down_sizes"]!!.jsonArray.map { it.jsonPrimitive.long }) { n, deadline -> request(down(n), null, ua, timeout, deadline) }
        // the gauge holds the download's result through the upload, not its last request's speed
        summary(emptyList(), downs, emptyList())["down_bps"]?.jsonPrimitive?.longOrNull?.let { progress(SpeedPhase.Down, it / 8) }
        val ups = ladder(SpeedPhase.Up, plan["up_sizes"]!!.jsonArray.map { it.jsonPrimitive.long }) { n, deadline ->
            request(target["up_url"]!!.jsonPrimitive.content, n, ua, timeout, deadline)
        }
        val r = summary(rtt, downs, ups)
        Log.i(TAG, "result: $r")
        fun n(k: String) = r[k]?.jsonPrimitive?.longOrNull
        return SpeedResult(n("ping_ms"), n("jitter_ms"), n("down_bps"), n("up_bps"))
    }

    /** Core's summary of the samples (ping, jitter, p90 bits per second). */
    private fun summary(rtt: List<Long>, downs: List<Pair<Long, Long>>, ups: List<Pair<Long, Long>>): JsonObject {
        val samples = buildJsonObject {
            putJsonArray("rtt_ms") { rtt.forEach { add(it) } }
            putJsonArray("down") { downs.forEach { (b, ms) -> add(buildJsonArray { add(b); add(ms) }) } }
            putJsonArray("up") { ups.forEach { (b, ms) -> add(buildJsonArray { add(b); add(ms) }) } }
        }
        return json.parseToJsonElement(speedSummarise(samples.toString())).jsonObject
    }

    /** One request; returns the bytes moved (partial when cut at [deadline]). */
    private fun request(url: String, upload: Long?, ua: String, timeout: Int, deadline: Long, active: () -> Boolean): Long {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        c.setRequestProperty("User-Agent", ua)
        try {
            var moved = 0L
            val buf = ByteArray(64 * 1024)
            if (upload != null) {
                c.doOutput = true; c.requestMethod = "POST"; c.setFixedLengthStreamingMode(upload)
                c.outputStream.use { o ->
                    while (moved < upload && System.currentTimeMillis() < deadline && active()) {
                        val k = minOf(buf.size.toLong(), upload - moved).toInt(); o.write(buf, 0, k); moved += k
                    }
                }
                if (moved == upload) c.responseCode
                return moved
            }
            c.inputStream.use { i ->
                while (System.currentTimeMillis() < deadline && active()) { val k = i.read(buf); if (k < 0) break; moved += k }
            }
            return moved
        } finally {
            c.disconnect()
        }
    }
}
