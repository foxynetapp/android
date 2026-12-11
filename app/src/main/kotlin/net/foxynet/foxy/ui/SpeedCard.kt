package net.foxynet.foxy.ui

import net.foxynet.foxy.logged
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import net.foxynet.foxy.app.SpeedPhase
import net.foxynet.foxy.app.SpeedResult
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.GlassBox
import kotlin.math.min
import kotlin.math.sqrt

/*
 * The speed test card: one row of the gauge box (72 dp round button <-> 250 x 188 dual-arc gauge) and a text / results column, with animated
 * transitions. Motion is read in the layout and draw phases only (no recomposition per frame: old phones).
 */

/** The card's layout at one moment of a state change. Modes: 0 idle/failed, 1 running, 2 done. */
internal data class SpeedMotion(
    val w: Float, val h: Float, val gap: Float, val svg: Float, val labels: Float,
    val resW: Float, val resOp: Float, val resX: Float, val retest: Float,
)

private fun emphasized(t: Float) = 1f - (1f - t).let { it * it * it * it * it }
private fun ease(t: Float) = 1f - (1f - t) * (1f - t)

/** `ms` since the change; every transition ends by 900 ms. */
internal fun speedMotion(from: Int, to: Int, ms: Float): SpeedMotion {
    fun at(delay: Float, dur: Float, e: (Float) -> Float) = e(((ms - delay) / dur).coerceIn(0f, 1f))
    fun mix(a: Float, b: Float, k: Float) = a + (b - a) * k
    fun run(m: Int) = m == 1
    fun on(b: Boolean) = if (b) 1f else 0f
    val resW = floatArrayOf(210f, 0f, 196f)
    val grow = at(0f, 600f, ::emphasized)
    return SpeedMotion(
        w = mix(if (run(from)) 250f else 72f, if (run(to)) 250f else 72f, grow),
        h = mix(if (run(from)) 188f else 72f, if (run(to)) 188f else 72f, grow),
        gap = mix(on(!run(from)) * 16f, on(!run(to)) * 16f, grow),
        svg = mix(on(run(from)), on(run(to)), at(150f, 400f, ::ease)),
        labels = mix(on(from != 2), on(to != 2), at(0f, 300f, ::ease)),
        resW = mix(resW[from], resW[to], grow),
        resOp = mix(on(!run(from)), on(!run(to)), at(200f, 450f, ::ease)),
        resX = mix(on(run(from)) * 16f, on(run(to)) * 16f, at(100f, 600f, ::emphasized)),
        retest = if (to == 2 && from != 2) at(500f, 400f, ::ease) else 1f,
    )
}

/** Each progress segment's share: ping, download, upload. */
private val SEGMENTS = floatArrayOf(0.10f, 0.45f, 0.45f)

/** Segment fills and whole seconds left: ping by samples, the throughput phases by time. */
internal fun speedProgress(phase: SpeedPhase, pings: Int, inPhaseMs: Long, samples: Int, budget: Long): Pair<FloatArray, Long> {
    val part = inPhaseMs.coerceAtMost(budget).toFloat() / budget
    val (fill, leftMs) = when (phase) {
        SpeedPhase.Ping -> floatArrayOf((pings.toFloat() / samples).coerceAtMost(1f), 0f, 0f) to 2 * budget
        SpeedPhase.Down -> floatArrayOf(1f, part, 0f) to 2 * budget - inPhaseMs.coerceAtMost(budget)
        SpeedPhase.Up -> floatArrayOf(1f, 1f, part) to budget - inPhaseMs.coerceAtMost(budget)
    }
    // never "0 s left" while it runs: a phase can finish a little after its budget
    return fill to ((leftMs + 999) / 1000).coerceAtLeast(1)
}

/** Share of the arc for [mbps] (square-root scale, 100 Mb/s full). */
private fun frac(mbps: Float) = sqrt(mbps.coerceIn(0f, 100f) / 100f)

/** Live values: bytes per second (Android's SpeedTest progress) to megabits per second. */
private fun mbps(bytesPerSec: Long) = bytesPerSec * 8 / 1e6f

/** Results: core's `down_bps` / `up_bps` are already bits per second. */
private fun resultMbps(bitsPerSec: Long) = bitsPerSec / 1e6f

/** Paints [share] of one gauge arc (viewBox 220 x 165, "meet"-scaled into this box), round caps; mirrored in RTL. */
private fun DrawScope.arc(r: Float, width: Float, share: Float, color: Color, rtl: Boolean) {
    if (share <= 0f) return
    val k = min(size.width / 220f, size.height / 165f)
    val ox = (size.width - 220f * k) / 2f
    val oy = (size.height - 165f * k) / 2f
    // both arcs centre on (110, 104) and span 240 degrees from 150 (lower left) clockwise over the top
    drawArc(
        color, if (rtl) 30f else 150f, (if (rtl) -240f else 240f) * share.coerceAtMost(1f), false,
        topLeft = Offset(ox + (110f - r) * k, oy + (104f - r) * k), size = Size(2 * r * k, 2 * r * k),
        style = Stroke(width * k, cap = StrokeCap.Round),
    )
}

private sealed interface Speed {
    data object Idle : Speed
    data class Running(val phase: SpeedPhase, val ping: Long?, val down: Long, val up: Long, val pings: Int, val since: Long) : Speed
    data class Done(val r: SpeedResult, val via: String?, val at: Long) : Speed
    data class Failed(val message: String?) : Speed
}

/**
 * The "Speed test" heading with its note and the card. [server]: the selected server's name while connected (the
 * note's "Through …"); [samples] / [budget]: core's latency samples and phase budget (the progress bar).
 */
@Composable
internal fun SpeedSection(st: MainState, s: Strings, server: String?, actions: MainActions) {
    val c = Foxy.colors
    var speed by remember { mutableStateOf<Speed>(Speed.Idle) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = rememberCoroutineScope()
    val view = androidx.compose.ui.platform.LocalView.current
    val on = st == MainState.On
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) { job?.cancel(); job = null; if (speed is Speed.Running) speed = Speed.Idle }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs); job?.cancel() }
    }
    val limits = remember { actions.speedTest().limits() }
    fun start() {
        if (speed is Speed.Running) return
        val via = server.takeIf { on }
        speed = Speed.Running(SpeedPhase.Ping, null, 0, 0, 0, System.currentTimeMillis())
        job = scope.launch {
            val r = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    actions.speedTest().run { p, v ->
                        scope.launch {
                            val cur = speed as? Speed.Running ?: return@launch
                            val since = if (cur.phase != p) System.currentTimeMillis() else cur.since
                            speed = when (p) {
                                SpeedPhase.Ping -> cur.copy(phase = p, ping = v, pings = cur.pings + 1, since = since)
                                SpeedPhase.Down -> cur.copy(phase = p, down = v, since = since)
                                SpeedPhase.Up -> cur.copy(phase = p, up = v, since = since)
                            }
                        }
                    }
                }
            }
            if (speed !is Speed.Running) return@launch
            // the end of a test is felt: confirm for a result, reject for a failure (a cancel is silent)
            r.onSuccess { speed = Speed.Done(it, via, System.currentTimeMillis()); view.outcomeHaptic(true) }
                .logged("speed", "speed test").onFailure { if (it !is kotlinx.coroutines.CancellationException) { speed = Speed.Failed(it.message); view.outcomeHaptic(false) } }
        }
    }
    fun cancel() { job?.cancel(); job = null; speed = Speed.Idle }
    // connecting, disconnecting or switching server makes a running test's numbers meaningless: stop it
    LaunchedEffect(st, server) { if (speed is Speed.Running) cancel() }

    fun whenText(at: Long): String = when (val m = (System.currentTimeMillis() - at) / 60_000) {
        0L -> s.t("ui-speed-now")
        in 1..59 -> s.t("ui-speed-min-ago", "n" to s.num(m.toString()))
        else -> s.t("ui-speed-h-ago", "n" to s.num((m / 60).toString()))
    }
    val note = when (val sp = speed) {
        is Speed.Done -> if (sp.via != null) s.t("ui-speed-note-through", "name" to sp.via, "when" to whenText(sp.at)) else s.t("ui-speed-note-direct-done", "when" to whenText(sp.at))
        else -> s.t(if (on) "ui-speed-note-tunnel" else "ui-speed-note-direct")
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FText(s.t("ui-speed-title"), 13.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f).semantics { heading() })
        FText(note, 11.sp, color = c.muted)
    }
    Spacer(Modifier.height(8.dp))

    // the transition clock: written per frame, read only in layout / draw lambdas
    val mode = when (speed) { is Speed.Running -> 1; is Speed.Done -> 2; else -> 0 }
    val ctx = LocalContext.current
    val still = remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    val trans = remember { intArrayOf(mode, mode) } // from, to
    val clock = remember { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
    if (mode != trans[1]) { trans[0] = trans[1]; trans[1] = mode; clock.floatValue = if (still) Float.POSITIVE_INFINITY else 0f }
    LaunchedEffect(mode) {
        if (still) return@LaunchedEffect
        val t0 = withFrameMillis { it }
        while (clock.floatValue < 900f) withFrameMillis { clock.floatValue = (it - t0).toFloat() }
    }
    val motion = { speedMotion(trans[0], trans[1], clock.floatValue) }

    val (d, u) = when (val sp = speed) {
        is Speed.Running -> mbps(sp.down) to mbps(sp.up)
        is Speed.Done -> (sp.r.downBps?.let(::resultMbps) ?: 0f) to (sp.r.upBps?.let(::resultMbps) ?: 0f)
        else -> 0f to 0f
    }
    // the gauge eases towards each reading (they arrive a few times a second): a critically damped spring keeps its
    // speed when the target moves, so the arcs glide instead of jumping; none when animations are off
    val ease = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = 40f)
    // read only in the arcs' draw lambda: the frames redraw the arcs, not this card; the digits stay exact
    val dEased = if (still) null else androidx.compose.animation.core.animateFloatAsState(d, ease, label = "speed-down")
    val uEased = if (still) null else androidx.compose.animation.core.animateFloatAsState(u, ease, label = "speed-up")
    val dArc = { dEased?.value ?: d }
    val uArc = { uEased?.value ?: u }
    GlassBox(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Gauge(speed, d, u, dArc, uArc, s, motion, ::start, ::cancel)
                    if (speed is Speed.Running) Legend(s)
                }
                // the row gap (16 <-> 0)
                Spacer(Modifier.layout { m, _ -> val p = m.measure(Constraints.fixed(0, 0)); layout(motion().gap.dp.roundToPx(), 0) { p.place(0, 0) } })
                // the text / results column: animated width over a fixed-width inner, so the text doesn't re-wrap
                Box(
                    Modifier.layout { m, _ ->
                        val p = m.measure(Constraints())
                        // the width moves even while the column is empty (it re-centres the gauge)
                        layout(motion().resW.dp.roundToPx(), p.height) { p.place(0, 0) }
                    }.clipToBounds().graphicsLayer {
                        val mm = motion()
                        alpha = if (mode == 1) 0f else mm.resOp
                        translationX = mm.resX.dp.toPx() // physical: not mirrored in RTL
                    },
                ) {
                    when (val sp = speed) {
                        is Speed.Idle, is Speed.Failed -> IdleText(sp, on, s)
                        is Speed.Done -> Results(sp.r, s)
                        is Speed.Running -> {}
                    }
                }
            }
            (speed as? Speed.Running)?.let { ProgressBar(it, s, limits, still) }
        }
    }
}

@Composable
private fun Gauge(speed: Speed, d: Float, u: Float, dArc: () -> Float, uArc: () -> Float, s: Strings, motion: () -> SpeedMotion, start: () -> Unit, cancel: () -> Unit) {
    val c = Foxy.colors
    val rtl = s.rtl
    val track = if (c.dark) Color(0x29E3E8EF) else Color(0x1A1D2736)
    // the tracks' glow (a drop-shadow of the translucent track): two wider, fainter strokes
    val glow = if (c.dark) listOf(10f to Color(0x05E3E8EF), 28f to Color(0x02E3E8EF)) else listOf(4f to Color(0x051D2736), 20f to Color(0x021D2736))
    Box(Modifier.layout { m, _ ->
        val mm = motion()
        val w = mm.w.dp.roundToPx(); val h = mm.h.dp.roundToPx()
        val p = m.measure(Constraints.fixed(w, h))
        layout(w, h) { p.place(0, 0) }
    }) {
        // arcs and tracks: drawn only while visible, faded through a layer (no recomposition per frame)
        Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }.graphicsLayer { alpha = motion().svg }) {
            if (motion().svg <= 0f) return@Canvas
            for ((grow, gc) in glow) { arc(88f, 11f + grow, 1f, gc, rtl); arc(68f, 8f + grow, 1f, gc, rtl) }
            arc(88f, 11f, 1f, track, rtl); arc(68f, 8f, 1f, track, rtl)
            arc(88f, 11f, frac(dArc()), c.brandFg, rtl); arc(68f, 8f, frac(uArc()), c.upload, rtl)
        }
        // scale labels at fixed spots (viewBox units); 100 sits on the left in RTL
        val marks = listOf("0", "6", "25", "56", "100")
        val spots = listOf(22.53f to 157.5f, 22.53f to 56.5f, 110f to 6f, 197.47f to 56.5f, 197.47f to 157.5f)
        Box(Modifier.fillMaxSize().clearAndSetSemantics { }.graphicsLayer { motion().let { alpha = it.svg * it.labels } }) {
            for ((i, xy) in spots.withIndex()) {
                FText(s.num(if (rtl) marks[4 - i] else marks[i]), 9.sp, mono = true, color = c.muted, modifier = Modifier.layout { m, cs ->
                    val p = m.measure(Constraints())
                    val (bw, bh) = cs.maxWidth to cs.maxHeight
                    val k = min(bw / 220f, bh / 165f)
                    val x = (bw - 220f * k) / 2f + xy.first * k
                    val y = (bh - 165f * k) / 2f + xy.second * k
                    // the whole box, so the parent Box doesn't put it at its RTL start; physical spots (`place`, not
                    // `placeRelative`): RTL swaps only the marks
                    layout(bw, bh) { p.place((x - p.width / 2f).toInt(), (y - 9.dp.toPx()).toInt()) }
                })
            }
        }
        when (speed) {
            is Speed.Idle, is Speed.Failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { SpeedButton(Icon.Speed, s.t("ui-speed-start"), 28, start) }
            // foxyFade: 0.4 s after 0.5 s, from 80 % and transparent
            is Speed.Done -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                SpeedButton(Icon.Refresh, s.t("ui-speed-retest"), 26, start, Modifier.graphicsLayer { val r = motion().retest; alpha = r; scaleX = 0.8f + 0.2f * r; scaleY = scaleX })
            }
            is Speed.Running -> Live(speed, d, u, s, cancel)
        }
    }
}

/** The 72 dp round button of the idle and done states (a muted ring, glow, fg icon). */
@Composable
private fun SpeedButton(icon: Icon, label: String, iconDp: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = Foxy.colors
    Box(
        modifier.size(72.dp).dropShadow(CircleShape, Shadow(18.dp, c.glow)).clip(CircleShape).border(1.5.dp, c.muted, CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { FIcon(icon, c.fg, iconDp.dp) }
}

/** The gauge's centre while running: phase, down big, up smaller, Cancel; centred at 63 % of the box's height. */
@Composable
private fun Live(sp: Speed.Running, d: Float, u: Float, s: Strings, cancel: () -> Unit) {
    val c = Foxy.colors
    val latin = !s.rtl
    val phase = s.t(when (sp.phase) { SpeedPhase.Ping -> "ui-speed-phase-ping"; SpeedPhase.Down -> "ui-speed-phase-down"; SpeedPhase.Up -> "ui-speed-phase-up" })
    fun num(v: Float) = s.num("%.1f".format(java.util.Locale.ROOT, v))
    val live = "↓ ${num(d)} ↑ ${num(u)} ${s.t("ui-unit-mbps")}" + (sp.ping?.let { ", ${s.num(it.toString())} ${s.t("ui-unit-ms")}" } ?: "")
    Column(
        // laid out at the full gauge width and centred on the box, so the text doesn't wrap while the box grows
        Modifier.layout { m, cs ->
            val full = maxOf(cs.maxWidth, 250.dp.roundToPx())
            val p = m.measure(Constraints(minWidth = full, maxWidth = full))
            layout(cs.maxWidth, cs.maxHeight) { p.place((cs.maxWidth - full) / 2, (cs.maxHeight * 0.63f - p.height / 2f).toInt()) }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // letter spacing only in Latin script: it would pull Persian's joined letters apart
        FText(phase, 10.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = if (latin) 0.8.sp else 0.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Column(Modifier.clearAndSetSemantics { contentDescription = live }, horizontalAlignment = Alignment.CenterHorizontally) {
            FText("↓ ${num(d)}", 30.sp, FontWeight.Bold, color = c.brandFg, tabular = true, lineHeight = 33.sp, letterSpacing = if (latin) (-0.9).sp else 0.sp)
            FText("↑ ${num(u)}", 16.sp, FontWeight.SemiBold, color = c.upload, tabular = true)
        }
        Box(
            Modifier.padding(top = 4.dp).heightIn(min = 24.dp).clip(RoundedCornerShape(4.dp)).clickable(role = Role.Button, onClick = cancel).padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.material3.Text(
                s.t("ui-cancel"),
                style = androidx.compose.ui.text.TextStyle(fontFamily = fontFor(s), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = c.fg2, textDecoration = TextDecoration.Underline),
            )
        }
    }
}

@Composable
private fun Legend(s: Strings) {
    val c = Foxy.colors
    Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        for ((color, key) in listOf(c.brandFg to "ui-speed-legend-down", c.upload to "ui-speed-legend-up")) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(10.dp, 3.dp).background(color, RoundedCornerShape(2.dp)))
                FText(s.t(key), 11.sp, color = c.muted)
            }
        }
    }
}

@Composable
private fun IdleText(sp: Speed, on: Boolean, s: Strings) {
    val c = Foxy.colors
    val failed = sp is Speed.Failed
    val title = if (failed) s.t("ui-speed-failed") else s.t("ui-speed-check")
    val sub = if (failed) (sp as Speed.Failed).message ?: s.t("ui-speed-fail-sub") else s.t(if (on) "ui-speed-sub-tunnel" else "ui-speed-sub-direct")
    Column(
        Modifier.width(210.dp).semantics(mergeDescendants = true) { if (failed) liveRegion = LiveRegionMode.Assertive },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        FText(title, 14.sp, FontWeight.SemiBold, color = if (failed) c.err else c.fg)
        FText(sub, 12.sp, color = c.muted, lineHeight = 17.4.sp)
    }
}

@Composable
private fun Results(r: SpeedResult, s: Strings) {
    val c = Foxy.colors
    val latin = !s.rtl
    fun mb(b: Long?) = b?.let { s.num("%.1f".format(java.util.Locale.ROOT, resultMbps(it))) } ?: "—"
    val tiles = listOf(
        Triple("ui-speed-res-down", mb(r.downBps), "ui-unit-mbps") to c.brandFg,
        Triple("ui-speed-res-up", mb(r.upBps), "ui-unit-mbps") to c.upload,
        Triple("ui-speed-res-ping", r.pingMs?.let { s.num(it.toString()) } ?: "—", "ui-unit-ms") to c.muted,
        Triple("ui-speed-res-jitter", r.jitterMs?.let { s.num(it.toString()) } ?: "—", "ui-unit-ms") to c.muted,
    )
    Column(Modifier.width(196.dp).semantics { contentDescription = s.t("ui-speed-results") }, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (pair in tiles.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((t, color) in pair) {
                    val (k, v, unit) = t
                    val said = if (v == "—") s.t("ui-speed-not-measured") else v
                    Column(
                        Modifier.width(95.dp).clearAndSetSemantics { contentDescription = "${s.t(k)} $said ${s.t(unit)}" }.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp),
                    ) {
                        FText(s.t(k), 10.sp, FontWeight.SemiBold, color = color, letterSpacing = if (latin) 0.5.sp else 0.sp)
                        Row(verticalAlignment = Alignment.Bottom) {
                            FText(v, 17.sp, FontWeight.SemiBold, tabular = true, modifier = Modifier.alignByBaseline())
                            FText(" ${s.t(unit)}", 10.sp, color = c.muted, modifier = Modifier.alignByBaseline())
                        }
                    }
                }
            }
        }
    }
}

/**
 * One bar under the running gauge: ping 10 %, download 45 %, upload 45 %, the phase and the
 * seconds left. The fill ticks in the draw phase; the text recomposes once a second.
 */
@Composable
private fun ProgressBar(sp: Speed.Running, s: Strings, limits: Pair<Int, Long>, still: Boolean) {
    val c = Foxy.colors
    val track = if (c.dark) Color(0x29E3E8EF) else Color(0x1A1D2736)
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(100); now.longValue = System.currentTimeMillis() } }
    // reduced motion: the bar steps once a second
    fun progress() = speedProgress(sp.phase, sp.pings, (now.longValue - sp.since).coerceAtLeast(0).let { if (still) it / 1000 * 1000 else it }, limits.first, limits.second)
    val left by remember(sp) { derivedStateOf { progress().second } }
    val name = s.t(when (sp.phase) { SpeedPhase.Ping -> "ui-speed-bar-ping"; SpeedPhase.Down -> "ui-speed-legend-down"; SpeedPhase.Up -> "ui-speed-legend-up" })
    val n = s.num(left.toString())
    // the progressbar value in 5 % steps, so it doesn't recompose on every tick
    val value by remember(sp) { derivedStateOf { (progress().first.zip(SEGMENTS.toList()).sumOf { (f, w) -> (f * w).toDouble() } * 20).toInt() / 20f } }
    Column(
        Modifier.fillMaxWidth().semantics {
            contentDescription = s.t("ui-speed-progress-label")
            progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
            stateDescription = s.t("ui-speed-progress", "phase" to name, "n" to n)
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val rtl = s.rtl
        Box(Modifier.fillMaxWidth().height(4.dp).drawBehind {
            val (fill, _) = progress()
            val gap = 2.dp.toPx()
            val usable = size.width - 2 * gap
            var x = 0f
            for (i in 0..2) {
                val w = usable * SEGMENTS[i]
                val l = if (rtl) size.width - x - w else x
                drawRoundRect(track, Offset(l, 0f), Size(w, size.height), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                val fw = w * fill[i]
                if (fw > 0f) drawRoundRect(c.fg, Offset(if (rtl) l + w - fw else l, 0f), Size(fw, size.height), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                x += w + gap
            }
        })
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
            FText(name, 12.sp, color = c.muted, modifier = Modifier.weight(1f))
            FText(s.t("ui-speed-left", "n" to n), 12.sp, color = c.muted, tabular = true)
        }
    }
}
