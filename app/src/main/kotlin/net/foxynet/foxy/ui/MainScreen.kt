package net.foxynet.foxy.ui

import androidx.compose.runtime.CompositionLocalProvider

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import net.foxynet.foxy.ui.theme.outerGlow
import net.foxynet.foxy.ui.theme.sheetBlur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import net.foxynet.foxy.R
import net.foxynet.foxy.app.AppState
import net.foxynet.foxy.app.Conn
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.FoxyColors
import net.foxynet.foxy.ui.theme.Fonts
import net.foxynet.foxy.ui.theme.GlassBox
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.glass
import net.foxynet.foxy.ui.theme.foxyBackground

/** Hero geometry (top bar 64, chip 25, gap 12, globe area 340, card sheet at 451). */
private val SHEET_TOP = 451.dp
private const val BAR_AFTER_PX = 300f

enum class MainState { Empty, Off, Connecting, On, Error }

/** Outcome haptics (connected, a speed test's result): confirm, or reject for a failure. The system's haptics setting applies. */
internal fun android.view.View.outcomeHaptic(ok: Boolean) {
    performHapticFeedback(
        if (android.os.Build.VERSION.SDK_INT >= 30) (if (ok) android.view.HapticFeedbackConstants.CONFIRM else android.view.HapticFeedbackConstants.REJECT)
        else android.view.HapticFeedbackConstants.LONG_PRESS,
    )
}

/**
 * Connected and a failed connect: the strongest haptic the View API has (LONG_PRESS, a heavy click). CONFIRM and
 * REJECT are lighter, and some phones (MIUI) play nothing for them. A failure is two pulses. The system's
 * haptics setting applies.
 */
internal fun android.view.View.connectionHaptic(ok: Boolean) {
    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    if (!ok) postDelayed({ performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }, 150)
}

fun AppState.mainState(): MainState = when {
    empty -> MainState.Empty
    else -> when (session.conn) {
        Conn.Disconnected -> MainState.Off
        is Conn.Connecting -> MainState.Connecting
        is Conn.Connected -> MainState.On
        is Conn.Error -> MainState.Error
    }
}

/** Looks: the power button, the bar button and the status chip per state. */
private data class Look(val bg: Color, val bd: Color, val fg: Color, val label: String, val chipBg: Color, val chipFg: Color, val chip: String)

private fun look(st: MainState, c: FoxyColors): Look {
    fun plain(label: String, chip: String) = Look(c.surface2, c.border, c.fg, label, c.raised, c.fg2, chip)
    return when (st) {
        MainState.Empty -> plain("ui-add-server", "ui-status-empty")
        MainState.Off -> plain("ui-connect", "ui-status-disconnected")
        MainState.Connecting -> Look(c.brandSoft, c.brand, c.brandFg, "ui-cancel", c.warnSoft, c.warn, "ui-status-connecting")
        MainState.On -> Look(FoxyColors.Connected, FoxyColors.ConnectedBorder, FoxyColors.ConnectedIcon, "ui-disconnect", c.okSoft, c.ok, "ui-status-connected")
        MainState.Error -> plain("ui-retry", "ui-status-error").copy(bd = c.err, fg = c.err, chipBg = c.errSoft, chipFg = c.err)
    }
}

/** What the main screen asks the shell to do. */
interface MainActions {
    fun toggle()
    fun openServers()
    fun openAdd(kind: String? = null)
    fun openSettings()
    fun openShare()
    fun openPalette()
    fun openLog()
    fun exportLog()
    fun checkIp()
    /** Re-tests the shown server's latency (the ping tile's refresh). */
    fun testPing()
    fun dns(): String?
    fun lanIp(): String?
    fun speedTest(): net.foxynet.foxy.app.SpeedTest
}

@Composable
fun MainScreen(state: AppState, s: Strings, actions: MainActions, source: Modifier, banner: @Composable (Modifier) -> Unit = {}) {
    val c = Foxy.colors
    val st = state.mainState()
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val l = look(st, c)
    var problemH by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val view = androidx.compose.ui.platform.LocalView.current
    // connected, disconnected (or a connect that failed) is felt; not on first show, nor between Connecting steps
    var lastSt by remember { mutableStateOf<MainState?>(null) }
    LaunchedEffect(st) {
        val prev = lastSt
        lastSt = st
        if (prev != null && prev != st) when (st) {
            MainState.On -> view.connectionHaptic(true)
            MainState.Error -> view.connectionHaptic(false)
            MainState.Off -> if (prev == MainState.On || prev == MainState.Connecting) view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            else -> {}
        }
    }
    val navBar = WindowInsets.navigationBars.getBottom(density)
    // once the section is open the hint and its chevrons fade out, keeping their place (nothing moves); back at the top
    var hintShown by remember { mutableStateOf(true) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.value == 0 }.collect { if (it) hintShown = true } // arriving at the top, not resting there: an unlock starts at 0
    }
    // folding first would shrink the scroll's target under it (a jump); at the bottom the fold happens above the view
    val glide = tween<Float>(500, easing = androidx.compose.animation.core.FastOutSlowInEasing)
    val toProblem: () -> Unit = { hintShown = false; scope.launch { scroll.animateScrollTo(scroll.maxValue, glide) } }
    val lock = remember(scroll) {
        ProblemLock(scroll, scope, with(density) { 140.dp.toPx() }, { scroll.maxValue - problemH + navBar }, { toProblem() }) {
            view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
    }
    Box(Modifier.fillMaxSize().nestedScroll(lock)) {
        // The backdrop every glass surface blurs: background glows and the globe (never the glass itself).
        Box(Modifier.fillMaxSize().foxyBackground(c).then(source).statusBarsPadding()) {
            HeroColumn {
                // Fades as the sheet covers it: Haze can't blur the content over it.
                Box(Modifier.align(Alignment.Center).requiredSize(380.dp).graphicsLayer {
                    alpha = 1f - 0.75f * (scroll.value / 300f).coerceIn(0f, 1f)
                    // a cached layer: a scroll only changes the alpha it's composited with, never its content
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                }) {
                    // the spin pauses while the card is scrolled over the globe (it re-rendered on most scroll frames)
                    val cardOver by remember { androidx.compose.runtime.derivedStateOf { scroll.value > 40 } }
                    CompositionLocalProvider(LocalGlobePaused provides (LocalGlobePaused.current || cardOver)) {
                        Globe(globeState(st, state), c.dark, Modifier.fillMaxSize())
                    }
                }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            // The hero stays put (sticky) while the card sheet scrolls over it; it lives in the scroll content
            // so its controls get the touches the scroller doesn't take.
            val covered = scroll.value > 120
            Box(
                Modifier.statusBarsPadding().height(SHEET_TOP).fillMaxWidth().graphicsLayer { translationY = scroll.value.toFloat() }
                    .then(if (covered) Modifier.clearAndSetSemantics { } else Modifier)
                    .graphicsLayer { alpha = (1f - scroll.value / 220f).coerceIn(0f, 1f) },
            ) {
                Hero(st, l, state, s, actions)
            }
            CardSheet(st, state, s, actions, { problemH = it }, { lock.progress }, hintShown, Modifier.graphicsLayer { translationY = -lock.lift }, toProblem)
        }
        AnimatedVisibility(
            scroll.value > BAR_AFTER_PX && st != MainState.Empty,
            enter = fadeIn(tween(300)) + slideInVertically(tween(300)) { -it / 4 } + scaleIn(tween(300), 0.96f),
            exit = fadeOut(tween(300)) + slideOutVertically(tween(300)) { -it / 4 } + scaleOut(tween(300), 0.96f),
        ) { ConnectionBar(st, l, state, s, actions) }
        // a critical provider announcement, under the top bar; it gives way to the compact bar on scroll
        if (scroll.value <= BAR_AFTER_PX) banner(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp))
        TopBar(scroll.value > 10, s, actions)
    }
}

// ---------- top bar ----------

@Composable
private fun TopBar(solid: Boolean, s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val haze = LocalHaze.current
    val bar = Modifier.statusBarsPadding().padding(start = 10.dp, end = 10.dp, top = 8.dp).fillMaxWidth().heightIn(min = 52.dp)
    Row(
        (if (solid) bar.glass(c, LocalHaze.current, GlassLevel.Bar, RoundedCornerShape(18.dp)).background(c.bg.copy(alpha = 0.8f)) else bar)
            .padding(start = if (solid) 14.dp else 6.dp, end = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Image(painterResource(R.drawable.logo), null, Modifier.size(26.dp))
        FText("Foxy", 15.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
        // Buttons are glass on the transparent bar and flat on the glass one (never nest glass).
        fun Modifier.btn(shape: RoundedCornerShape) = if (solid) this.clip(shape) else this.glass(c, haze, GlassLevel.Glass, shape)
        Row(
            Modifier.heightIn(min = 42.dp).btn(CircleShape)
                .clickable(role = Role.Button, onClickLabel = s.t("ui-add-label")) { actions.openAdd() }
                .semantics { contentDescription = s.t("ui-add-label") }
                .padding(start = 12.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FIcon(Icon.Plus, c.fg, 18.dp)
            FText(s.t("ui-add"), 14.sp, FontWeight.SemiBold)
        }
        // the command palette on touch.
        RoundButton(Icon.Search, s.t("ui-kb-palette"), 42.dp, Modifier.btn(CircleShape)) { actions.openPalette() }
        RoundButton(Icon.Cog, s.t("ui-settings"), 42.dp, Modifier.btn(CircleShape)) { actions.openSettings() }
    }
}

@Composable
fun RoundButton(icon: Icon, label: String, size: Dp, modifier: Modifier = Modifier, tint: Color = Foxy.colors.fg, iconSize: Dp = 20.dp, enabled: Boolean = true, shape: androidx.compose.ui.graphics.Shape = CircleShape, onClick: () -> Unit) {
    Box(
        modifier.size(size).clip(shape).clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { FIcon(icon, tint, iconSize) }
}

// ---------- connection bar ----------

@Composable
private fun ConnectionBar(st: MainState, l: Look, state: AppState, s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val sel = state.shown
    Row(
        Modifier.statusBarsPadding().padding(start = 10.dp, end = 10.dp, top = 66.dp).fillMaxWidth().heightIn(min = 52.dp)
            .glass(c, LocalHaze.current, GlassLevel.Bar, RoundedCornerShape(18.dp)).background(c.bg.copy(alpha = 0.8f)).padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(9.dp).dropShadow(CircleShape, Shadow(10.dp, l.chipFg)).background(l.chipFg, CircleShape))
        Column(Modifier.weight(1f)) {
            FText(sel?.name.orEmpty(), 13.sp, FontWeight.SemiBold, maxLines = 1)
            FText("${s.t(l.chip)} · ${sel?.let { protocolLabel(s, it.protocol) }.orEmpty()}", 11.sp, color = c.muted, maxLines = 1)
        }
        val bg by animateColorAsState(l.bg, tween(250), label = "bar-bg")
        val bd by animateColorAsState(l.bd, tween(250), label = "bar-bd")
        val fg by animateColorAsState(l.fg, tween(250), label = "bar-fg")
        Row(
            Modifier.heightIn(min = 38.dp)
                .then(if (st == MainState.On) Modifier.outerGlow(FoxyColors.ConnectedBorder.copy(alpha = 0.45f), 16.dp, 19.dp) else Modifier)
                .clip(CircleShape).background(bg).border(1.dp, bd, CircleShape)
                .clickable(role = Role.Button) { actions.toggle() }.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            FIcon(Icon.Power, fg, 14.dp, stroke = 2.4f)
            FText(s.t(l.label), 13.sp, FontWeight.SemiBold, color = fg)
        }
    }
}

// ---------- hero ----------

private fun globeState(st: MainState, state: AppState) = when (st) {
    MainState.On -> GlobeState.Connected(state.shown?.country.orEmpty())
    MainState.Connecting -> GlobeState.Connecting
    MainState.Error -> GlobeState.Error
    else -> GlobeState.Idle
}

/** The hero's layout (status chip, then the 360x340 globe area), shared by the backdrop and the controls. */
@Composable
private fun HeroColumn(chip: @Composable () -> Unit = { Spacer(Modifier.height(25.dp)) }, area: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 74.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.heightIn(min = 25.dp), contentAlignment = Alignment.Center) { chip() }
        Box(Modifier.width(360.dp).height(340.dp)) { area() }
    }
}

@Composable
private fun Hero(st: MainState, l: Look, state: AppState, s: Strings, actions: MainActions) {
    HeroColumn(chip = {
        Row(
            Modifier.heightIn(min = 25.dp).clip(CircleShape).background(l.chipBg).padding(horizontal = 11.dp)
                .clearAndSetSemantics { liveRegion = LiveRegionMode.Polite; contentDescription = s.t(l.chip) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).background(l.chipFg, CircleShape))
            FText(s.t(l.chip), 13.sp, FontWeight.SemiBold, color = l.chipFg)
        }
    }) {
        val c = Foxy.colors
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // a connect sends one green ring out from the globe's centre
            var was by remember { mutableStateOf(st) }
            LaunchedEffect(st) { if (st != MainState.On) was = st }
            if (st == MainState.On && was != MainState.On) ConnectBurst { was = MainState.On }
            // the power button and the connected label hand over with a scale and fade (Off, Connecting and Error
            // share the button, which animates its colours)
            AnimatedContent(
                st, contentAlignment = Alignment.Center, label = "hero",
                contentKey = { when (it) { MainState.Empty -> 0; MainState.On -> 1; else -> 2 } },
                transitionSpec = {
                    // no clip: the pin label draws above its bounds, with a glow
                    ((fadeIn(tween(320, 120)) + scaleIn(tween(420, 120), 0.6f)) togetherWith (fadeOut(tween(200)) + scaleOut(tween(260), 0.6f)))
                        .using(androidx.compose.animation.SizeTransform(clip = false))
                },
            ) { st ->
            when (st) {
                MainState.Empty -> Column(
                    Modifier.size(120.dp).dropShadow(CircleShape, Shadow(18.dp, c.glow)).clip(CircleShape).background(c.surface2)
                        .border(1.5.dp, c.muted, CircleShape).clickable(role = Role.Button) { actions.openAdd() },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    FIcon(Icon.Plus, c.fg, 34.dp)
                    FText(s.t("ui-add-server"), 12.sp, FontWeight.SemiBold)
                }
                MainState.On -> PinLabel(state, s, actions)
                else -> PowerButton(st, look(st, c), s, actions)
            }
            }
        }
    }
}

@Composable
private fun PowerButton(st: MainState, l: Look, s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val bg by animateColorAsState(l.bg, tween(250), label = "power-bg")
    val bd by animateColorAsState(l.bd, tween(250), label = "power-bd")
    val fg by animateColorAsState(l.fg, tween(250), label = "power-fg")
    Box(Modifier.size(160.dp), contentAlignment = Alignment.Center) {
        if (st == MainState.Connecting) {
            // a 10px halo breathes while connecting (1.6 s)
            val t = rememberInfiniteTransition(label = "halo")
            val a by t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "halo-a")
            Box(Modifier.size(160.dp).alpha(a).border(10.dp, c.brand.copy(alpha = 0.12f), CircleShape))
        }
        Box(
            Modifier.size(140.dp).clip(CircleShape).background(bg).border(2.dp, bd, CircleShape)
                .clickable(role = Role.Button, onClickLabel = s.t(l.label)) { actions.toggle() }
                .semantics { contentDescription = s.t(l.label) },
            contentAlignment = Alignment.Center,
        ) { FIcon(Icon.Power, fg, 46.dp, stroke = 2f) }
    }
}

/** One ring that grows from the power button's size and fades as the session comes up (900 ms, once). */
@Composable
private fun ConnectBurst(done: () -> Unit) {
    val p = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) { p.animateTo(1f, tween(900, easing = androidx.compose.animation.core.FastOutSlowInEasing)); done() }
    if (p.value < 1f) Box(
        Modifier.size(140.dp).graphicsLayer { scaleX = 1f + 1.4f * p.value; scaleY = scaleX; alpha = 1f - p.value }
            .border(3.dp, FoxyColors.ConnectedBorder, CircleShape).clearAndSetSemantics { },
    )
}

/** Connected: the city label above the pin, with the disconnect button. */
@Composable
private fun PinLabel(state: AppState, s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val sel = state.shown
    val name = sel?.name.orEmpty()
    val cc = sel?.country.orEmpty()
    val green = FoxyColors.ConnectedBorder
    Column(Modifier.offset(y = (-(14 + 35)).dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.outerGlow(green.copy(alpha = 0.30f), 30.dp, 18.dp)
                .glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(18.dp))
                .background(c.bg.copy(alpha = 0.88f)).border(1.dp, green.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Flag(cc, s, 22.dp)
            Column {
                FText(name, 14.sp, FontWeight.SemiBold, maxLines = 1)
                if (cc.isNotEmpty()) FText("${s.country(cc)} · $name", 11.sp, color = c.muted, maxLines = 1)
            }
            Box(
                Modifier.padding(start = 4.dp).size(40.dp).dropShadow(CircleShape, Shadow(18.dp, green.copy(alpha = 0.45f)))
                    .clip(CircleShape).background(FoxyColors.Connected).border(1.dp, green, CircleShape)
                    .clickable(role = Role.Button, onClickLabel = s.t("ui-disconnect-from", "name" to name)) { actions.toggle() }
                    .semantics { contentDescription = s.t("ui-disconnect-from", "name" to name) },
                contentAlignment = Alignment.Center,
            ) { FIcon(Icon.Power, FoxyColors.ConnectedIcon, 18.dp, stroke = 2.4f) }
        }
        Box(Modifier.width(2.dp).height(12.dp).background(Brush.verticalGradient(listOf(green.copy(alpha = 0.8f), green.copy(alpha = 0f)))))
    }
}

// ---------- card sheet ----------

@Composable
private fun CardSheet(st: MainState, state: AppState, s: Strings, actions: MainActions, problemHeight: (Int) -> Unit, pull: () -> Float, hintShown: Boolean, modifier: Modifier, toProblem: () -> Unit) {
    val c = Foxy.colors
    val sheetShape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    Column(
        modifier.fillMaxWidth().sheetBlur(c, LocalHaze.current, sheetShape)
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (st == MainState.Empty) FirstServerCard(s, actions) else ServerCard(st, state, s, actions)
            Box(Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 176.dp)) {
                if (st == MainState.Error) ErrorBox(state, s, actions, toProblem)
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (st != MainState.Empty) Stats(st, state, s, actions)
                    if (st == MainState.On && state.lanPorts.isNotEmpty()) LanProxy(state, s, actions)
                    Addresses(state, s, actions)
                }
            }
            val shown by androidx.compose.animation.core.animateFloatAsState(if (hintShown) 1f else 0f, tween(250), label = "hint")
            Column(
                Modifier.graphicsLayer { alpha = shown }.clip(RoundedCornerShape(8.dp))
                    .then(if (hintShown) Modifier.clickable(role = Role.Button, onClick = toProblem) else Modifier.clearAndSetSemantics { })
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                FText(s.t("ui-problem-link"), 12.sp, FontWeight.Medium, color = c.muted)
                PullChevrons(pull())
            }
        }
        // the space keeps the section's title below the screen until the pull unlocks it; measured with it, so the lock moves too
        Column(Modifier.onSizeChanged { problemHeight(it.height) }) {
            Spacer(Modifier.height(56.dp))
            ProblemSection(st, state, s, actions)
        }
    }
}

/** One chevron at rest; while the section is pulled, three that light up one by one as the pull nears the unlock. */
@Composable
private fun PullChevrons(progress: Float) {
    val c = Foxy.colors
    if (progress <= 0f) { FIcon(Icon.ChevronDown, c.muted, 16.dp); return }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy((-9).dp)) {
        for (i in 0 until 3) {
            val lit = ((progress * 3f) - i).coerceIn(0f, 1f)
            FIcon(Icon.ChevronDown, lerp(c.muted.copy(alpha = 0.35f), c.fg, lit), 16.dp)
        }
    }
}

/**
 * "Have a problem?" is locked under the main frame: swiping up from where the "Logs below"
 * hint shows only stretches the sheet a little ([pull], 0.3x on screen) and lights the chevrons; released past
 * [unlockPx] of finger travel, [open] scrolls down to the section, else it springs back. Flings never cross the
 * lock. Scrolling back up locks it again; the hint's tap (animateScrollTo, no nested scroll) goes straight there.
 */
private class ProblemLock(
    val scroll: androidx.compose.foundation.ScrollState,
    val scope: kotlinx.coroutines.CoroutineScope,
    val unlockPx: Float,
    /** The scroll value where the hint above the section is fully on screen (0 when it shows at rest). */
    val lockAt: () -> Int,
    val open: () -> Unit,
    val tick: () -> Unit,
) : NestedScrollConnection {
    var pull by androidx.compose.runtime.mutableFloatStateOf(0f)
    val progress get() = (pull / unlockPx).coerceIn(0f, 1f)
    /** How far the pull lifts the sheet on screen. */
    val lift get() = pull * 0.3f

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        val down = -available.y // > 0: the page moves on towards the section
        if (pull > 0f) {
            if (source != NestedScrollSource.UserInput) return available
            val was = pull
            pull = (pull + down).coerceAtLeast(0f)
            if (was < unlockPx && pull >= unlockPx) tick()
            return available
        }
        val at = lockAt().coerceAtLeast(0)
        if (down <= 0f || scroll.value > at) return Offset.Zero
        val past = down - (at - scroll.value) // the part of this step beyond the lock
        if (past <= 0f) return Offset.Zero
        if (source == NestedScrollSource.UserInput) pull = past
        return Offset(0f, -past)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (pull <= 0f) return Velocity.Zero
        val unlocked = pull >= unlockPx
        if (unlocked) {
            // the lift becomes real scroll in the same frame, so the scroll down starts where the sheet already is
            val by = lift
            pull = 0f
            scroll.dispatchRawDelta(by)
            open()
        } else scope.launch { androidx.compose.animation.core.animate(pull, 0f) { v, _ -> pull = v } }
        return available
    }
}

@Composable
private fun ServerCard(st: MainState, state: AppState, s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val sel = state.shown
    val name = sel?.name.orEmpty()
    val group = sel?.let { state.group(it.group)?.name }.orEmpty()
    val green = FoxyColors.ConnectedBorder
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth()
            .then(if (st == MainState.On) Modifier.outerGlow(green.copy(alpha = 0.28f), 28.dp, 16.dp) else Modifier)
            .glass(c, LocalHaze.current, GlassLevel.Glass, shape)
            .then(if (st == MainState.On) Modifier.border(1.dp, green.copy(alpha = 0.55f), shape) else Modifier)
            .padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = s.t("ui-change-server", "name" to name)) { actions.openServers() }
                .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Flag(sel?.country.orEmpty(), s, 28.dp)
            Column(Modifier.weight(1f)) {
                FText(name, 15.sp, FontWeight.SemiBold, maxLines = 1)
                FText("${sel?.let { protocolLabel(s, it.protocol) }.orEmpty()} · $group", 12.sp, color = c.muted, maxLines = 1)
            }
            FIcon(Icon.ChevronDown, c.muted, 16.dp)
        }
        RoundButton(Icon.Share, s.t("ui-share-server", "name" to name), 40.dp, tint = c.muted, iconSize = 17.dp) { actions.openShare() }
    }
}

@Composable
private fun FirstServerCard(s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val rows = listOf(
        Triple(Icon.Paste, "ui-add-paste", "paste"), Triple(Icon.Qr, "ui-add-qr", "qr"),
        Triple(Icon.File, "ui-add-file", "file"), Triple(Icon.Pencil, "ui-add-manual", "manual"),
    )
    GlassBox(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 16.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FText(s.t("ui-empty-title"), 16.sp, FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                FText(s.t("ui-empty-body"), 12.sp, color = c.muted, lineHeight = 18.sp)
            }
            for ((icon, title, kind) in rows) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { actions.openAdd(kind) }.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(c.field).border(1.dp, c.fieldBorder, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) { FIcon(icon, c.fg, 18.dp) }
                    Column(Modifier.weight(1f)) {
                        FText(s.t(title), 14.sp, FontWeight.SemiBold)
                        FText(s.t("$title-hint"), 11.sp, color = c.muted, maxLines = 1)
                    }
                    FIcon(if (s.rtl) Icon.ChevronLeft else Icon.ChevronRight, c.muted, 16.dp)
                }
            }
        }
    }
}

@Composable
private fun Stats(st: MainState, state: AppState, s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val dash = "—"
    val testing = state.shown?.id in state.testing
    val ping = state.shown?.let { state.latency[it.id]?.ms }?.toString() ?: dash
    val rates = if (st == MainState.On) liveRates() else null
    fun mbps(bps: Double?) = bps?.let { "%.1f".format(it * 8 / 1e6) } ?: dash
    val tiles = listOf(Triple("ui-stat-up", mbps(rates?.first), "ui-unit-mbps"), Triple("ui-stat-ping", ping, "ui-unit-ms"), Triple("ui-stat-down", mbps(rates?.second), "ui-unit-mbps"))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, value, unit) in tiles) {
            val isPing = label == "ui-stat-ping"
            GlassBox(Modifier.weight(1f)) {
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.padding(horizontal = 8.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    FText(s.t(label), 10.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.6.sp)
                    FText(s.num(value), 19.sp, FontWeight.SemiBold, tabular = true)
                    FText(s.t(if (isPing && testing) "ui-lat-testing" else unit), 10.sp, color = c.muted)
                }
                if (isPing && state.shown != null)
                    RoundButton(Icon.Refresh, s.t("ui-test-latency"), 32.dp, Modifier.align(Alignment.TopEnd).alpha(if (testing) 0.4f else 1f),
                        tint = c.muted, iconSize = 14.dp, enabled = !testing) { actions.testPing() }
            }
        }
    }
}

/** How other devices on this network use the proxy (Allow LAN connections): address:port, each port SOCKS5 and HTTP. */
@Composable
private fun LanProxy(state: AppState, s: Strings, actions: MainActions) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val c = Foxy.colors
    val ip = remember(state.session.conn) { actions.lanIp() }
    GlassBox(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 2.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                FText(s.t("ui-lan-proxy"), 12.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.6.sp, modifier = Modifier.weight(1f))
                FText(s.t("ui-lan-protocols"), 11.sp, color = c.muted)
            }
            for (port in state.lanPorts) {
                val addr = ip?.let { "$it:$port" }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 42.dp).semantics(mergeDescendants = true) { }.padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FText(addr ?: s.t("ui-lan-no-network", "port" to port.toString()), 13.sp, mono = addr != null, color = if (addr == null) c.muted else c.fg, modifier = Modifier.weight(1f))
                    RoundButton(Icon.Copy, s.t("ui-copy-address", "what" to s.t("ui-lan-proxy")), 40.dp, if (addr == null) Modifier.alpha(0.4f) else Modifier,
                        tint = c.muted, iconSize = 15.dp, enabled = addr != null) {
                        ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("LAN", addr))
                    }
                }
            }
        }
    }
}

@Composable
private fun Addresses(state: AppState, s: Strings, actions: MainActions) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val c = Foxy.colors
    GlassBox(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 2.dp)) {
            for ((i, label) in listOf("IP", "DNS").withIndex()) {
                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x2E7F8CA0)))
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 42.dp).semantics(mergeDescendants = true) { }
                        .padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FText(label, 12.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.6.sp, modifier = Modifier.weight(1f))
                    // the IP is fetched after each connect and on tap (Cloudflare); DNS is read locally
                    val value = if (label == "IP") state.ip else remember(state.session.conn) { actions.dns() }
                    if (label == "IP" && value == null) {
                        if (state.checkingIp) FText(s.t("ui-lat-testing"), 12.sp, color = c.muted)
                        else RoundButton(Icon.Refresh, s.t("ui-info-public-ip"), 40.dp, tint = c.fg2, iconSize = 16.dp) { actions.checkIp() }
                    } else FText(value?.let { if (label == "IP") maskIp(it) else it } ?: "—", 13.sp, mono = true, align = TextAlign.End, modifier = Modifier.widthIn(min = 108.dp))
                    RoundButton(Icon.Copy, s.t("ui-copy-address", "what" to label), 40.dp, if (value == null) Modifier.alpha(0.4f) else Modifier,
                        tint = c.muted, iconSize = 15.dp, enabled = value != null) {
                        ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText(label, value))
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorBox(state: AppState, s: Strings, actions: MainActions, toProblem: () -> Unit) {
    val c = Foxy.colors
    val id = (state.session.conn as? Conn.Error)?.message.orEmpty()
    val reason = s.t(id)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(c.errSoft).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Lead(s.t(uniffi.foxy.errorHeading(id)), c.err, reason)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // neutral solid: brand orange is reserved
            Pill(s.t("ui-retry"), c.fg, c.bg, null) { actions.toggle() }
            Pill(s.t("ui-details-logs"), Color.Transparent, c.fg, c.border, toProblem)
        }
    }
}

@Composable
fun Pill(text: String, bg: Color, fg: Color, border: Color?, onClick: () -> Unit) = Pill(text, bg, fg, border, Modifier, onClick)

@Composable
fun Pill(text: String, bg: Color, fg: Color, border: Color?, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).background(bg)
            .then(if (border != null) Modifier.border(1.dp, border, RoundedCornerShape(8.dp)) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { FText(text, 13.sp, FontWeight.SemiBold, color = fg) }
}

@Composable
private fun ProblemSection(st: MainState, state: AppState, s: Strings, actions: MainActions) {
    val c = Foxy.colors
    val (title, body, fg) = when (st) {
        MainState.Empty -> Triple("ui-diag-empty-title", s.t("ui-diag-empty"), c.muted)
        MainState.Off -> Triple("ui-diag-off-title", s.t("ui-diag-off"), c.muted)
        MainState.Connecting -> Triple("ui-diag-connecting-title", "", c.muted)
        MainState.On -> Triple("ui-diag-on-title", s.t("ui-diag-on"), c.ok)
        MainState.Error -> Triple("ui-diag-error-title", (state.session.conn as? Conn.Error)?.message?.let { s.t(it) }.orEmpty(), c.err)
    }
    val border = when (st) { MainState.On -> FoxyColors.ConnectedBorder.copy(alpha = 0.40f); MainState.Error -> c.err.copy(alpha = 0.45f); else -> null }
    // the system navigation bar overlaps edge-to-edge content on some phones: the last buttons clear it
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp)) {
        FText(s.t("ui-problem-title"), 15.sp, FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(8.dp))
        GlassBox(Modifier.fillMaxWidth().then(if (border != null) Modifier.border(1.dp, border, RoundedCornerShape(16.dp)) else Modifier)) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.padding(top = 6.dp).size(8.dp).background(fg, CircleShape))
                Lead(s.t(title), fg, body)
            }
        }
        Spacer(Modifier.height(22.dp))
        SpeedSection(st, s, state.shown?.name.takeIf { state.session.conn is Conn.Connected }, actions)
        Spacer(Modifier.height(22.dp))
        FText(s.t("ui-info-title"), 13.sp, FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        Spacer(Modifier.height(8.dp))
        val sel = state.shown
        val info = listOf(
            "ui-info-server" to (sel?.let { if (it.country.isNullOrEmpty()) it.name else "${it.name} · ${it.country.uppercase()}" } ?: "—"),
            "ui-info-protocol" to (sel?.let { protocolLabel(s, it.protocol) } ?: "—"),
            "ui-info-engine" to (state.engine ?: "—"),
            // the mode the running attempt uses (a TUN-only server ignores the proxy modes)
            "ui-info-traffic-mode" to (state.session.trafficMode.takeIf { state.session.conn is Conn.Connected }
                ?.let { s.t(when (it) { "SystemProxy" -> "traffic-proxy"; "LocalProxy" -> "traffic-local-proxy"; else -> "ui-traffic-tun" }) } ?: "—"),
            "ui-info-session" to ((state.session.conn as? Conn.Connected)?.let { sessionClock(it.connectedMs) } ?: "—"),
        )
        GlassBox(Modifier.fillMaxWidth()) {
            Column {
                for ((i, kv) in info.withIndex()) {
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0x2E7F8CA0)))
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        FText(s.t(kv.first), 12.sp, color = c.muted, modifier = Modifier.weight(1f))
                        FText(kv.second, 12.sp, mono = true, maxLines = 1)
                    }
                }
            }
        }
        // what the session couldn't apply (IP rules only, the route limit, a DNS fallback): core's notices
        for (n in state.session.notices) {
            FText(s.t(n), 12.sp, color = c.muted, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp))
        }
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassAction(Icon.Terminal, s.t("ui-logs-view"), Modifier.weight(1f)) { actions.openLog() }
            GlassAction(Icon.Download, s.t("ui-logs-export"), Modifier.weight(1f)) { actions.exportLog() }
        }
    }
}

@Composable
private fun GlassAction(icon: Icon, text: String, modifier: Modifier, onClick: () -> Unit) {
    val c = Foxy.colors
    Row(
        modifier.heightIn(min = 48.dp).glass(c, LocalHaze.current, shape = RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        FIcon(icon, c.fg, 16.dp)
        FText(text, 13.sp, FontWeight.Medium)
    }
}

// ---------- live values (only while this screen is visible: battery) ----------

/**
 * Up/down bytes per second of Foxy's own UID (the engines' protected sockets carry all tunnel traffic), sampled
 * once a second while the screen is started; nothing runs when it isn't.
 */
@Composable
private fun liveRates(): Pair<Double, Double>? {
    var rates by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            val uid = android.os.Process.myUid()
            var last = android.net.TrafficStats.getUidTxBytes(uid) to android.net.TrafficStats.getUidRxBytes(uid)
            var t = System.nanoTime()
            while (true) {
                kotlinx.coroutines.delay(1000)
                val now = android.net.TrafficStats.getUidTxBytes(uid) to android.net.TrafficStats.getUidRxBytes(uid)
                val dt = (System.nanoTime() - t) / 1e9
                rates = ((now.first - last.first) / dt).coerceAtLeast(0.0) to ((now.second - last.second) / dt).coerceAtLeast(0.0)
                last = now; t = System.nanoTime()
            }
        }
    }
    return rates
}

/** Session time from the runner's connected milliseconds, ticking only while visible. */
@Composable
private fun sessionClock(connectedMs: Long?): String {
    val base = remember(connectedMs) { (connectedMs ?: 0) to android.os.SystemClock.elapsedRealtime() }
    var now by remember { mutableStateOf(base.second) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(base) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { now = android.os.SystemClock.elapsedRealtime(); kotlinx.coroutines.delay(1000) }
        }
    }
    val sec = (base.first + now - base.second) / 1000
    return LocalStrings.current.num("%02d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60))
}

// ---------- shared bits ----------

/** "91.*.*.7": the first and last part of an address; copy copies it all. */
fun maskIp(ip: String): String {
    val sep = if (':' in ip) ':' else '.'
    val parts = ip.split(sep)
    return if (parts.size < 3) ip else (listOf(parts.first()) + List(parts.size - 2) { "*" } + parts.last()).joinToString(sep.toString())
}

fun protocolLabel(s: Strings, id: String): String = s.t("protocol-$id").let { if (it == "protocol-$id") id.uppercase() else it }

/** Bold coloured lead-in followed by plain text, one paragraph. */
@Composable
fun Lead(strong: String, color: Color, rest: String) {
    val c = Foxy.colors
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold)) { append(strong) }
            append(" "); append(rest)
        },
        style = TextStyle(fontFamily = fontFor(LocalStrings.current), fontSize = 13.sp, lineHeight = 19.sp, color = c.fg2),
    )
}

/** Country code chip (`--raised` tile, mono 11/500): the fallback when there is no flag. */
@Composable
fun CodeChip(code: String, modifier: Modifier = Modifier) {
    val c = Foxy.colors
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(c.raised).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
        FText(code.uppercase().ifEmpty { "··" }, 11.sp, FontWeight.Medium, color = c.fg2, mono = true)
    }
}

@Composable
fun FText(
    text: String, size: TextUnit, weight: FontWeight = FontWeight.Normal, modifier: Modifier = Modifier, color: Color = Foxy.colors.fg,
    maxLines: Int = Int.MAX_VALUE, mono: Boolean = false, tabular: Boolean = false, letterSpacing: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified, align: TextAlign? = null,
) {
    Text(
        text, modifier, maxLines = maxLines, overflow = TextOverflow.Ellipsis, textAlign = align,
        style = TextStyle(
            fontFamily = if (mono) Fonts.mono else fontFor(LocalStrings.current), fontSize = size, fontWeight = weight, color = color,
            letterSpacing = letterSpacing, lineHeight = lineHeight, fontFeatureSettings = if (tabular) "tnum" else null,
        ),
    )
}

val LocalStrings = androidx.compose.runtime.staticCompositionLocalOf { Strings("en", emptyMap()) }

fun fontFor(s: Strings) = if (s.locale == "fa") Fonts.persian else Fonts.sans
