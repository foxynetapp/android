package net.foxynet.foxy.ui

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** True while a sheet covers the globe: it stops spinning (it's also the glass sheets' blur source). */
val LocalGlobePaused = compositionLocalOf { false }

/** One dot set with its trig done once: per frame, rotation is two products per dot, no sin/cos. */
private class Sphere(ll: FloatArray) {
    val n = ll.size / 2
    val cla = FloatArray(n) { cos(ll[2 * it]) }
    val sla = FloatArray(n) { sin(ll[2 * it]) }
    val clo = FloatArray(n) { cos(ll[2 * it + 1]) }
    val slo = FloatArray(n) { sin(ll[2 * it + 1]) }
}

/** Depth buckets: every dot in one is drawn with one drawPoints call (thousands of drawCircle calls were the jank). */
private const val BUCKETS = 8

sealed interface GlobeState {
    data object Idle : GlobeState
    data object Connecting : GlobeState
    data object Error : GlobeState
    /** Faces the server's country and highlights it. */
    data class Connected(val country: String) : GlobeState
}

/** The dots of `assets/globe.bin` (tools/globe-gen), in radians. */
class GlobeDots private constructor(
    val land: FloatArray, val sea: FloatArray, private val fineLat: FloatArray, private val fineLon: FloatArray,
    private val fineCc: Array<String>,
) {
    /** The 0.8° land dots of one country (lat, lon pairs). */
    fun country(cc: String): FloatArray {
        val code = cc.uppercase()
        val out = ArrayList<Float>()
        for (i in fineCc.indices) if (fineCc[i] == code) { out += fineLat[i]; out += fineLon[i] }
        return out.toFloatArray()
    }

    companion object {
        @Volatile private var cached: GlobeDots? = null

        fun load(ctx: Context): GlobeDots = cached ?: synchronized(this) {
            cached ?: read(ctx.assets.open("globe.bin").use { it.readBytes() }).also { cached = it }
        }

        private fun read(bytes: ByteArray): GlobeDots {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun rad(v: Short) = Math.toRadians(v / 100.0).toFloat()
            fun section(): Triple<FloatArray, FloatArray, Array<String>> {
                val n = b.int
                val la = FloatArray(n); val lo = FloatArray(n)
                val cc = Array(n) { "" }
                for (i in 0 until n) {
                    la[i] = rad(b.short); lo[i] = rad(b.short)
                    cc[i] = String(byteArrayOf(b.get(), b.get()))
                }
                return Triple(la, lo, cc)
            }
            fun pairs(t: Triple<FloatArray, FloatArray, Array<String>>) =
                FloatArray(t.first.size * 2) { if (it % 2 == 0) t.first[it / 2] else t.second[it / 2] }
            val land = section(); val sea = section(); val fine = section()
            return GlobeDots(pairs(land), pairs(sea), fine.first, fine.second, fine.third)
        }
    }
}

private const val TILT = 0.35f
private const val SPIN_IDLE = 0.15f
private const val SPIN_CONNECTING = 0.6f
private const val FRAME_NS = 33_000_000L

/**
 * The dotted globe:
 * radius 165 in a 380 box (scaled to the given size). It animates at 30 fps only while it moves (idle,
 * connecting, error), never when connected, never with animations off, and only while the screen is resumed.
 */
@Composable
fun Globe(state: GlobeState, dark: Boolean, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val dots = remember { GlobeDots.load(ctx) }
    val still = remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f } ||
        LocalGlobePaused.current
    val land = remember(dots) { Sphere(dots.land) }
    val sea = remember(dots) { Sphere(dots.sea) }
    // reused every frame: xy pairs per bucket (front land, back land, front sea), no allocation while spinning
    val buf = remember(dots) { Array(3 * BUCKETS) { FloatArray(2 * maxOf(land.n, sea.n)) } }
    val count = remember { IntArray(3 * BUCKETS) }
    val paint = remember { android.graphics.Paint().apply { isAntiAlias = true; strokeCap = android.graphics.Paint.Cap.ROUND } }
    var ang by remember { mutableFloatStateOf(Math.toRadians(-10.0).toFloat()) }
    val highlight = remember(state) { (state as? GlobeState.Connected)?.let { dots.country(it.country) } ?: FloatArray(0) }
    val tilt: Float
    val pin: Boolean
    if (state is GlobeState.Connected && highlight.isNotEmpty()) {
        // face the country's mean direction
        var x = 0f; var y = 0f; var z = 0f
        for (i in highlight.indices step 2) {
            val la = highlight[i]; val lo = highlight[i + 1]
            x += cos(la) * sin(lo); y += sin(la); z += cos(la) * cos(lo)
        }
        val n = sqrt(x * x + y * y + z * z)
        tilt = asin(y / n); ang = -atan2(x, z); pin = true
    } else {
        tilt = TILT; pin = false
    }
    val speed = when (state) {
        GlobeState.Idle, GlobeState.Error -> SPIN_IDLE
        GlobeState.Connecting -> SPIN_CONNECTING
        is GlobeState.Connected -> 0f
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(speed, still) {
        if (speed == 0f || still) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var last = 0L
            while (true) {
                withFrameNanos { t ->
                    if (last == 0L) last = t
                    if (t - last >= FRAME_NS) { ang += speed * (t - last) / 1e9f; last = t }
                }
            }
        }
    }
    val light = !dark
    val rgb = when (state) {
        is GlobeState.Connected -> if (light) Color(10, 150, 70) else Color(110, 231, 160)
        GlobeState.Connecting -> if (light) Color(190, 54, 0) else Color(252, 120, 82)
        GlobeState.Error -> if (light) Color(201, 35, 35) else Color(253, 116, 103)
        GlobeState.Idle -> if (light) Color(89, 105, 126) else Color(146, 160, 179)
    }
    // its own layer: the dots render to a texture only when they change, not on every frame of a scroll or
    // sheet over them (the paused globe was re-drawn in full for each frame of a Settings scroll)
    Canvas(modifier.clearAndSetSemantics { }.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
        val s = size.minDimension / 380f
        val r = 165f * s
        val c = center
        val ct = cos(tilt); val st = sin(tilt)
        val a = ang
        // projects (lat, lon) and returns depth z in [-1, 1]; writes x/y into the out array
        val out = FloatArray(2)
        fun proj(la: Float, lo: Float): Float {
            val l = lo + a
            val x = cos(la) * sin(l); val y = sin(la); val z = cos(la) * cos(l)
            out[0] = c.x + x * r; out[1] = c.y - (y * ct - z * st) * r
            return y * st + z * ct
        }
        drawCircle(rgb.copy(alpha = if (light) 0.18f else 0.14f), r, c, style = Stroke(1f * s))
        val ca = cos(a); val sa = sin(a)
        count.fill(0)
        fun add(b: Int, x: Float, y: Float) { val k = count[b]; buf[b][k] = x; buf[b][k + 1] = y; count[b] = k + 2 }
        // projects every dot of `sp` and sorts it into a bucket by depth (front and back get separate ranges)
        fun project(sp: Sphere, front: Int, back: Int) {
            for (i in 0 until sp.n) {
                val sl = sp.slo[i] * ca + sp.clo[i] * sa; val cl = sp.clo[i] * ca - sp.slo[i] * sa
                val x = sp.cla[i] * sl; val y = sp.sla[i]; val z = sp.cla[i] * cl
                val d = y * st + z * ct
                val px = c.x + x * r; val py = c.y - (y * ct - z * st) * r
                if (d > 0) add(front + (d * BUCKETS).toInt().coerceAtMost(BUCKETS - 1), px, py)
                else if (back >= 0) add(back + ((1 + d) * BUCKETS).toInt().coerceIn(0, BUCKETS - 1), px, py)
            }
        }
        project(sea, 2 * BUCKETS, -1)
        project(land, 0, BUCKETS)
        val k = if (light) 0.95f else 1f
        drawIntoCanvas { cv ->
            fun points(b: Int, alpha: Float, radius: Float) {
                if (count[b] == 0) return
                paint.color = rgb.copy(alpha = alpha.coerceIn(0f, 1f)).toArgb()
                paint.strokeWidth = 2 * radius * s
                cv.nativeCanvas.drawPoints(buf[b], 0, count[b], paint)
            }
            for (b in 0 until BUCKETS) {
                val z = (b + 0.5f) / BUCKETS // the bucket's middle depth stands for all its dots
                points(2 * BUCKETS + b, 0.07f * z, 0.5f) // sea, front only
                points(BUCKETS + b, (0.04f + 0.06f * z) * k, 0.7f) // land behind (z here is 1 + depth)
            }
            for (b in 0 until BUCKETS) {
                val z = (b + 0.5f) / BUCKETS
                points(b, (0.25f + 0.65f * z) * k, 1f + 0.6f * z) // land in front, over the rest
            }
        }
        val hl = if (light) Color(5, 120, 55) else Color(134, 239, 172)
        for (i in highlight.indices step 2) {
            if (proj(highlight[i], highlight[i + 1]) > 0) drawCircle(hl.copy(alpha = 0.95f), 1.9f * s, Offset(out[0], out[1]))
        }
        if (pin) {
            drawCircle(Color(0xFF22C55E), (5.5f + 1f) * s, c, style = Stroke(2f * s))
            drawCircle(if (light) Color(0xFF052E16) else Color.White, 3.6f * s, c)
        }
    }
}
