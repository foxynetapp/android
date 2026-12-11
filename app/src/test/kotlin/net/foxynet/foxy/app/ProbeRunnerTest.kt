package net.foxynet.foxy.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class ProbeRunnerTest {
    private fun t(id: Long, method: String? = "RealDelay") = ProbeTarget(id, method, "p-$id", null, "h$id", 443, null)

    /**
     * Core's plan for the fake: ids in order, grouped by [engineOf] in order of first appearance. Engines answer
     * [answers] (missing = an error), start as [start] says ("ok", "refuse", "hang").
     */
    private inner class FakeIo(val engineOf: (Long) -> String, val answers: Map<Long, Long>, val start: (ProbeGroup) -> String = { "ok" }) : ProbeIo {
        val trace = ConcurrentLinkedQueue<String>()
        val plans = ConcurrentLinkedQueue<List<Long>>()
        override fun plan(ids: List<Long>, realDelay: Boolean): List<ProbeGroup> {
            plans += ids
            val gs = LinkedHashMap<String, MutableList<ProbeTarget>>()
            for (id in ids) {
                val e = if (realDelay) engineOf(id) else "Direct"
                gs.getOrPut(e) { mutableListOf() } += if (e == "Direct") t(id, if (realDelay) "Icmp" else "TcpConnect") else t(id)
            }
            return gs.map { (e, v) -> ProbeGroup(e, if (e == "SingBox" || e == "Xray") "{}" else null, v) }
        }

        override fun batch(group: ProbeGroup, concurrency: Int, label: String): ProbeBatch {
            trace += "start ${group.engine} ${group.servers.map { it.id }} x$concurrency"
            val q = LinkedBlockingQueue<JsonObject>()
            fun ev(vararg p: Pair<String, Any>) = q.put(JsonObject(p.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) }))
            when (start(group)) {
                "refuse" -> { ev("started" to false, "error" to "bad config"); ev("done" to true) }
                "hang" -> {}
                else -> {
                    ev("started" to true)
                    for (s in group.servers) {
                        ev("tag" to s.tag!!, "begin" to true)
                        answers[s.id]?.let { ev("tag" to s.tag!!, "ms" to it) } ?: ev("tag" to s.tag!!, "error" to "context deadline exceeded")
                    }
                    ev("done" to true)
                }
            }
            return object : ProbeBatch {
                override fun next(waitMs: Int) = q.poll(waitMs.toLong(), TimeUnit.MILLISECONDS)
                override fun cancel() { trace += "cancel ${group.engine}" }
            }
        }

        override fun awg(t: ProbeTarget): Long = answers[t.id] ?: error("handshake did not complete")
        override fun direct(t: ProbeTarget): Long? = answers[t.id]
    }

    private fun run(io: FakeIo, ids: List<Long>, realDelay: Boolean = true, startMs: Long = 20_000): Map<Long, Latency> {
        val out = LinkedHashMap<Long, Latency>()
        runBlocking { ProbeRunner(io, {}, { "s$it" }, startMs).run(ids, realDelay, {}, { id, l -> synchronized(out) { out[id] = l } }) }
        return out
    }

    @Test
    fun groupsRunOneAtATimeInListOrderAndOnlyFailuresGetASecondPass() {
        val engine = mapOf(1L to "SingBox", 2L to "Xray", 3L to "SingBox", 4L to "Direct", 5L to "AmneziaWg")
        val io = FakeIo({ engine.getValue(it) }, mapOf(1L to 80L, 2L to 120L, 4L to 12L, 5L to 90L))
        val r = run(io, listOf(1, 2, 3, 4, 5))
        assertEquals(listOf("start SingBox [1, 3] x10", "cancel SingBox", "start Xray [2] x10", "cancel Xray", "start SingBox [3] x3", "cancel SingBox"), io.trace.toList())
        assertEquals(listOf(listOf(1L, 2L, 3L, 4L, 5L), listOf(3L)), io.plans.toList())
        assertEquals(Latency(80, "RealDelay"), r[1])
        assertEquals(Latency(null, "RealDelay"), r[3])
        assertEquals(Latency(12, "Icmp"), r[4])
        assertEquals(Latency(90, "RealDelay"), r[5])
    }

    @Test
    fun anEngineThatNeverComesUpFailsItsGroupAndTheNextGroupRuns() {
        val io = FakeIo({ if (it < 3) "SingBox" else "Xray" }, mapOf(3L to 50L), start = { if (it.engine == "SingBox") "hang" else "ok" })
        val r = run(io, listOf(1, 2, 3), startMs = 100)
        assertEquals(Latency(null, "RealDelay", engineFailed = true), r[1])
        assertEquals(Latency(null, "RealDelay", engineFailed = true), r[2])
        assertEquals(Latency(50, "RealDelay"), r[3])
        assertTrue(io.trace.toList().take(3) == listOf("start SingBox [1, 2] x10", "cancel SingBox", "start Xray [3] x10"))
    }

    @Test
    fun aGroupTheEngineRefusesIsSplitSoOneBadServerFailsAlone() {
        val io = FakeIo({ "SingBox" }, mapOf(1L to 70L, 3L to 60L), start = { if (it.servers.size > 1 || it.servers[0].id == 2L) "refuse" else "ok" })
        val r = run(io, listOf(1, 2, 3))
        assertEquals(Latency(70, "RealDelay"), r[1])
        assertEquals(Latency(null, "RealDelay", engineFailed = true), r[2])
        assertEquals(Latency(60, "RealDelay"), r[3])
    }

    @Test
    fun tcpOnlyRunsNoEngine() {
        val io = FakeIo({ "SingBox" }, mapOf(1L to 9L))
        val r = run(io, listOf(1), realDelay = false)
        assertEquals(Latency(9, "TcpConnect"), r[1])
        assertTrue(io.trace.isEmpty())
    }

    @Test
    fun cancellingStopsTheRunAndCancelsTheBatch() {
        val io = FakeIo({ "SingBox" }, emptyMap(), start = { "hang" })
        val out = mutableMapOf<Long, Latency>()
        runBlocking {
            val job = launch { ProbeRunner(io, {}, { "s$it" }).run(listOf(1, 2), true, {}, { id, l -> out[id] = l }) }
            delay(300)
            job.cancel()
            job.join()
        }
        assertTrue(out.isEmpty())
        assertEquals(listOf("start SingBox [1, 2] x10", "cancel SingBox"), io.trace.toList())
    }
}
