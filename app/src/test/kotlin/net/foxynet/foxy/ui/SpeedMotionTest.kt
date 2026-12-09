package net.foxynet.foxy.ui

import net.foxynet.foxy.app.SpeedPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The speed card's motion and progress. */
class SpeedMotionTest {
    @Test
    fun motionTimeline() {
        val idle = speedMotion(0, 0, 0f)
        assertEquals(listOf(72f, 72f, 16f, 0f, 210f, 1f, 0f), listOf(idle.w, idle.h, idle.gap, idle.svg, idle.resW, idle.resOp, idle.resX))
        val run = speedMotion(0, 1, 900f)
        assertEquals(listOf(250f, 188f, 0f, 1f, 1f, 0f, 0f, 16f), listOf(run.w, run.h, run.gap, run.svg, run.labels, run.resW, run.resOp, run.resX))
        val done = speedMotion(1, 2, 900f)
        assertEquals(listOf(72f, 0f, 0f, 196f, 1f, 0f, 1f), listOf(done.w, done.svg, done.labels, done.resW, done.resOp, done.resX, done.retest))
        // delays: arcs 0.15 s, results 0.2 s (opacity) and 0.1 s (slide), Retest 0.5 s
        val m = speedMotion(0, 1, 150f)
        assertEquals(0f, m.svg)
        assertTrue(m.w > 72f && m.w < 250f)
        val r = speedMotion(1, 2, 200f)
        assertEquals(0f, r.resOp); assertEquals(0f, r.retest)
        assertTrue(r.resX < 16f && r.resW > 0f)
        assertEquals(0f, speedMotion(1, 2, 500f).retest)
        assertTrue(speedMotion(1, 2, 700f).retest > 0f)
        // reduced motion: straight to the end
        assertEquals(run, speedMotion(0, 1, Float.POSITIVE_INFINITY))
    }

    @Test
    fun progressByPhase() {
        val (f1, l1) = speedProgress(SpeedPhase.Ping, 5, 400, 10, 8000)
        assertEquals(listOf(0.5f, 0f, 0f), f1.toList()); assertEquals(16L, l1)
        val (f2, l2) = speedProgress(SpeedPhase.Down, 10, 2000, 10, 8000)
        assertEquals(listOf(1f, 0.25f, 0f), f2.toList()); assertEquals(14L, l2)
        val (f3, l3) = speedProgress(SpeedPhase.Up, 10, 9000, 10, 8000)
        assertEquals(listOf(1f, 1f, 1f), f3.toList()); assertEquals(1L, l3)
    }
}
