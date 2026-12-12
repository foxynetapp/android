package net.foxynet.foxy.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.animation.core.animateFloat
import kotlin.math.roundToInt
import net.foxynet.foxy.R
import net.foxynet.foxy.app.Latency
import net.foxynet.foxy.app.AppState
import net.foxynet.foxy.app.Server
import net.foxynet.foxy.app.Group
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.flat
import net.foxynet.foxy.ui.theme.glass
import net.foxynet.foxy.ui.theme.outerGlow

/**
 * A sheet: slides up over a dark scrim, glass-strong, closed by the close button, a scrim
 * tap, a drag down, or the (predictive) back gesture, which moves the sheet with the finger.
 */
@Composable
fun SheetFrame(
    title: String, onClose: () -> Unit, maxHeight: Dp = 720.dp, back: (() -> Unit)? = null, fixedHeight: Dp? = null,
    canClose: () -> Boolean = { true }, crumb: String? = null, titleExtra: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    val c = Foxy.colors
    val density = LocalDensity.current
    val offset = remember { Animatable(800f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { offset.animateTo(0f, tween(260)) }
    val animatedHeight by androidx.compose.animation.core.animateDpAsState(fixedHeight ?: 0.dp, tween(220), label = "sheet-height")
    fun close() {
        if (!canClose()) { scope.launch { offset.animateTo(0f) }; return } // the caller asks first (unsaved changes)
        scope.launch { offset.animateTo(with(density) { 800.dp.toPx() }, tween(200)); onClose() }
    }
    val latestClose by androidx.compose.runtime.rememberUpdatedState { close() }
    // a list at its top hands a downward drag to the sheet, so a hard pull or fling from inside it closes too
    val pull = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            fun move(dy: Float) { scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { offset.snapTo((offset.value + dy).coerceAtLeast(0f)) } }
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y >= 0f || offset.value <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                val dy = maxOf(available.y, -offset.value) // pulled down, now back up: the sheet first, then the list
                move(dy)
                return androidx.compose.ui.geometry.Offset(0f, dy)
            }
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y <= 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                move(available.y)
                return androidx.compose.ui.geometry.Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (offset.value <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                if (offset.value > with(density) { 120.dp.toPx() } || available.y > 2000f) latestClose() else offset.animateTo(0f)
                return available
            }
        }
    }
    PredictiveBackHandler { progress ->
        try {
            progress.collect { e -> if (back == null) offset.snapTo(e.progress * with(density) { 120.dp.toPx() }) }
            if (back != null) back() else close()
        } catch (_: CancellationException) {
            offset.animateTo(0f)
        }
    }
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().background(c.scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { close() },
        )
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().statusBarsPadding().padding(top = 24.dp)
                .then(if (fixedHeight != null) Modifier.height(animatedHeight) else Modifier.heightIn(max = maxHeight))
                .graphicsLayer { translationY = offset.value }
                .glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                // Haze blurs only the backdrop layer, not the screen under the sheet: a dense tint.
                .background(c.bg.copy(alpha = 0.86f), RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .semantics { paneTitle = title }
                .draggable(
                    rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceAtLeast(0f)) } },
                    Orientation.Vertical,
                    onDragStopped = { v -> if (offset.value > with(density) { 120.dp.toPx() } || v > 2000f) close() else offset.animateTo(0f) },
                )
                .nestedScroll(pull)
                .navigationBarsPadding().imePadding(),
        ) {
            // grab handle (36x4): the sheet drags down to close
            Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(c.muted.copy(alpha = 0.4f)))
            }
            Row(Modifier.fillMaxWidth().padding(start = if (back != null) 8.dp else 20.dp, end = 10.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (back != null) RoundButton(if (LocalStrings.current.rtl) Icon.ChevronRight else Icon.ChevronLeft, LocalStrings.current.t("ui-back"), 44.dp, tint = c.muted) { back() }
                Column(Modifier.weight(1f)) {
                    if (crumb != null) FText(crumb, 11.sp, color = c.muted, maxLines = 1)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FText(title, 18.sp, FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f, fill = false).semantics { heading() })
                        titleExtra()
                    }
                }
                trailing()
                RoundButton(Icon.Close, LocalStrings.current.t("ui-close"), 44.dp, tint = c.muted) { close() }
            }
            content()
        }
    }
}

/**
 * The server picker: the group select with Edit and Update, the filter row, then the group's servers;
 * tapping one picks it, swiping it left tests its latency, right shares it; a long press also offers Delete outside a subscription.
 */
@Composable
fun ServerSheet(
    state: AppState, s: Strings, initialTab: Long? = null, usub: UsubActions, loginBusy: Boolean,
    onClose: () -> Unit, onEdit: (Server) -> Unit, onGroup: (Long?) -> Unit, latMethod: String, latChosen: Boolean, onTest: (List<Server>, String?) -> Unit, onStopTest: () -> Unit,
    onAdd: () -> Unit, onUpdate: (Long) -> kotlinx.coroutines.Job, onShare: (Server) -> Unit, onShareGroup: (Group) -> Unit,
    onDelete: (Server) -> Unit, onMove: (Server, Long) -> Unit, onPick: (Server) -> Unit,
) {
    val c = Foxy.colors
    val scope = rememberCoroutineScope()
    var tab by remember { mutableLongStateOf(initialTab?.takeIf { t -> state.groups.any { it.id == t } } ?: state.selected?.group ?: state.groups.firstOrNull()?.id ?: 1L) }
    var proto by remember { mutableStateOf("") }
    var cc by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf("provider") }
    var lat by remember { mutableStateOf(latMethod) }
    // after the first pick the latency button tests at once with that method (changed in Settings)
    var chosen by remember { mutableStateOf(latChosen) }
    var menu by remember { mutableStateOf<String?>(null) }
    var tag by remember(tab) { mutableStateOf<String?>(null) }
    var updating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Server?>(null) }
    var moving by remember { mutableStateOf<Server?>(null) }
    // fixed height: filtering must not shrink the sheet under the finger (as the log sheet)
    SheetFrame(s.t("ui-servers-title"), onClose, fixedHeight = 740.dp, trailing = {
        RoundButton(Icon.Plus, s.t("ui-add-label"), 44.dp, tint = c.fg2, iconSize = 20.dp) { onAdd() }
    }) {
        val group = state.group(tab)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Dropdown(
                s.t("ui-servers-title"), state.groups.map { g -> g.id.toString() to "${g.name} · ${s.num((state.servers[g.id]?.size ?: 0).toString())}" }, tab.toString(),
                Modifier.weight(1f),
                extra = { close -> MenuItem(s.t("ui-grp-new"), false, lead = { FIcon(Icon.Plus, c.fg2, 14.dp) }) { close(); onGroup(null) } },
            ) { tab = it.toLong(); proto = ""; cc = ""; menu = null }
            // squarish like the group select beside them (circles broke the row)
            val sq = RoundedCornerShape(12.dp)
            RoundButton(Icon.Pencil, s.t("ui-grp-edit"), 48.dp, Modifier.flat(c, sq), tint = c.fg2, iconSize = 18.dp, shape = sq) { onGroup(tab) }
            // only a subscription has something to fetch; shown for every group, greyed where it can't apply
            val canUpdate = group?.subscription == true && !updating
            Box(Modifier.size(48.dp).flat(c, sq), contentAlignment = Alignment.Center) {
                if (updating) Spinner(c.fg2, s.t("ui-grp-updating"))
                else RoundButton(Icon.Refresh, s.t("ui-grp-update"), 48.dp, Modifier.alpha(if (canUpdate) 1f else 0.4f), tint = c.fg2, iconSize = 18.dp, enabled = canUpdate, shape = sq) {
                    updating = true
                    scope.launch { onUpdate(tab).join(); updating = false }
                }
            }
            // the group as a list of its servers, or the subscription's URL (share.md)
            RoundButton(Icon.Share, s.t(if (group?.subscription == true) "ui-act-share-sub" else "ui-act-share-group"), 48.dp, Modifier.flat(c, sq),
                tint = c.fg2, iconSize = 18.dp, enabled = group != null, shape = sq) { group?.let(onShareGroup) }
        }
        val all = state.servers[tab].orEmpty()
        // provider tags (USUB) narrow the filtered rows further; a test covers the rows shown, in their order
        val tags = all.flatMap { it.display.tags }.distinct()
        val rows = visibleRows(all, proto, cc, sort, state.latency).let { r -> tag?.let { t -> r.filter { t in it.display.tags } } ?: r }
        val testing = rows.any { it.id in state.testing || it.id in state.queued }
        // filter row: Protocol and Country selects, then the latency method and sort menus
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val protos = all.map { it.protocol }.distinct()
            val ccs = all.mapNotNull { it.country?.takeIf(String::isNotBlank) }.distinct()
            val toggle = { m: String -> { menu = if (menu == m) null else m } }
            FilterControl(s.t("ui-filter-protocol"), if (proto.isEmpty()) s.t("ui-all-protocols") else protocolLabel(s, proto), null, menu == "proto", false, Modifier.weight(1f), onClick = toggle("proto")) {
                FilterMenu(s.t("ui-filter-protocol"), false, { menu = null }, showTitle = false) {
                    MenuItem(s.t("ui-all-protocols"), proto.isEmpty()) { proto = ""; menu = null }
                    for (p in protos) MenuItem(protocolLabel(s, p), proto == p) { proto = p; menu = null }
                }
            }
            FilterControl(s.t("ui-filter-country"), if (cc.isEmpty()) s.t("ui-all-countries") else s.country(cc), null, menu == "cc", false, Modifier.weight(1f), onClick = toggle("cc")) {
                FilterMenu(s.t("ui-filter-country"), false, { menu = null }, showTitle = false) {
                    MenuItem(s.t("ui-all-countries"), cc.isEmpty()) { cc = ""; menu = null }
                    for (k in ccs) MenuItem(s.country(k), cc == k, lead = { Flag(k, s, 22.dp) }) { cc = k; menu = null }
                }
            }
            val latKey = LAT_METHODS.firstOrNull { it.first == lat }?.second ?: "http"
            // on demand only: never a background loop (battery); a spinner while a test runs
            // while a run goes, the button stops it
            FilterControl(if (testing) s.t("ui-lat-stop") else s.t("ui-test-latency") + ": " + s.t("ui-lat-$latKey"), null, if (testing) Icon.Close else Icon.Bolt, menu == "lat", false, Modifier, c.fg2,
                onClick = { if (testing) onStopTest() else if (chosen) onTest(rows, null) else toggle("lat")() }) {
                FilterMenu(s.t("ui-test-latency-with"), true, { menu = null }) {
                    // Limitation: no unprivileged ICMP ping socket yet, so ICMP is left out; build it to list it
                    for ((m, k) in LAT_METHODS.filter { it.first != "Icmp" }) {
                        MenuItem(s.t("ui-lat-$k"), lat == m, s.t("ui-lat-$k-hint")) {
                            // picking a method (even the checked one) re-tests the group
                            lat = m; menu = null; chosen = true; onTest(rows, m)
                        }
                    }
                }
            }
            FilterControl(s.t("ui-sort-servers") + ": " + s.t("ui-sort-$sort"), null, Icon.Sort, menu == "sort", sort != "provider", Modifier, onClick = toggle("sort")) {
                FilterMenu(s.t("ui-sort-by"), true, { menu = null }) {
                    // Load only where the provider sends it
                    for (k in SORTS) if (k != "load-up" || all.any { it.display.load != null }) MenuItem(s.t("ui-sort-$k"), sort == k) { sort = k; menu = null }
                }
            }
        }
        if (rows.isEmpty() && all.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FText(s.t("ui-no-match"), 13.sp, color = c.muted)
                TextLink(s.t("ui-clear-filters")) { proto = ""; cc = ""; tag = null }
            }
        }
        val list = rememberLazyListState()
        // opening shows the selected server (two rows above it for context); keyed rows would keep the old first row
        // in view, so a new filter or order starts at the top
        var opened by remember { mutableStateOf(false) }
        LaunchedEffect(tab, proto, cc, sort, tag) {
            val i = rows.indexOfFirst { it.id == state.selected?.id }
            val head = (if (state.usub[tab] != null) 1 else 0) + (if (tags.isNotEmpty()) 1 else 0)
            list.scrollToItem(if (!opened && i >= 0) (head + i - 2).coerceAtLeast(0) else 0)
            opened = true
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 12.dp), state = list) {
            state.usub[tab]?.let { v -> item(key = "usub") { SubscriptionNotices(tab, v, usub, loginBusy) } }
            if (tags.isNotEmpty()) item(key = "tags") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(s.t("usub-tags-all"), tag == null) { tag = null }
                    for (t in tags) Chip(t, tag == t) { tag = if (tag == t) null else t }
                }
            }
            items(rows, key = { it.id }) { r ->
                val cur = r.id == state.selected?.id
                SwipeRow(r.name, s.t("ui-test-latency") + " · " + r.name, s.t("ui-share-server", "name" to r.name), !r.inert, { onTest(listOf(r), null) }, { onShare(r) },
                    { deleting = r }.takeIf { group?.subscription == false },
                    { moving = r }.takeIf { group?.subscription == false && state.groups.any { it.id != tab && !it.subscription } }) { swipe, onLongPress ->
                Row(
                    swipe.fillMaxWidth().heightIn(min = 56.dp)
                        // the selected server glows (a glow, not a tick)
                        .then(if (cur) Modifier.outerGlow(c.ok.copy(alpha = 0.35f), 14.dp, 12.dp).border(1.dp, c.ok.copy(alpha = 0.6f), RoundedCornerShape(12.dp)) else Modifier)
                        .clip(RoundedCornerShape(12.dp))
                        .then(if (cur) Modifier.background(c.ok.copy(alpha = 0.08f)) else Modifier)
                        // a row that can't connect is greyed and says why; it is still editable
                        .semantics { selected = cur } // the glow's meaning, for screen readers
                        // a long press opens the row's menu (the swipes' actions), also on a row that can't connect
                        .combinedClickable(role = Role.Button, onLongClick = onLongPress) { if (!r.inert) onPick(r) }.padding(horizontal = 10.dp)
                        .graphicsLayer { alpha = if (r.inert) 0.55f else 1f },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val entry = r.display.entryCountry?.takeIf { it != r.country }
                    if (entry != null) Row(
                        Modifier.semantics(mergeDescendants = true) { contentDescription = s.t("usub-entry-exit", "entry" to s.country(entry), "exit" to s.country(r.country.orEmpty())) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Flag(entry, s, 18.dp)
                        FIcon(if (s.rtl) Icon.ChevronLeft else Icon.ChevronRight, c.muted, 10.dp)
                        Flag(r.country.orEmpty(), s, 18.dp)
                    } else Flag(r.country.orEmpty(), s, 28.dp)
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FText(r.name, 14.sp, FontWeight.SemiBold, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                            if (!r.inert) StatusPill(r.display.status, s)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            val warn = r.inert || r.display.status == "Maintenance"
                            FText(serverDetail(r, s), 12.sp, color = if (warn) c.warn else c.muted, maxLines = 2, modifier = Modifier.weight(1f, fill = false))
                            r.display.load?.takeIf { !r.inert }?.let { LoadGauge(it, s) }
                        }
                    }
                    when {
                        r.id in state.testing -> LatencyPlaceholder(s.t("ui-lat-testing"))
                        r.id in state.queued -> FText(s.t("ui-lat-queued"), 12.sp, color = c.muted.copy(alpha = 0.7f))
                        else -> state.latency[r.id]?.let { LatencyResult(it, s) }
                    }
                    RoundButton(Icon.Pencil, s.t("ui-act-edit") + " " + r.name, 40.dp, tint = c.muted, iconSize = 16.dp) { onEdit(r) }
                }
                }
            }
        }
        if (rows.any { state.latency[it.id]?.let(::partial) == true && it.id !in state.testing }) {
            FText(s.t("ui-lat-partial-note"), 11.sp, color = c.muted, modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp))
        }
    }
    deleting?.let { r -> DeleteServerDialog(r.name, { deleting = null }) { deleting = null; onDelete(r) } }
    moving?.let { r -> MoveServerDialog(r.name, state.groups.filter { it.id != r.group && !it.subscription }, { moving = null }) { moving = null; onMove(r, it) } }
}

/** ui-act-move: the other user groups the server can go to (a subscription holds only its provider's servers). */
@Composable
private fun MoveServerDialog(name: String, groups: List<Group>, onCancel: () -> Unit, onMove: (Long) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val title = s.t("ui-act-move") + " · " + name
    androidx.compose.ui.window.Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(20.dp))
                .background(c.bg.copy(alpha = 0.9f), RoundedCornerShape(20.dp)).padding(20.dp).semantics { paneTitle = title },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FText(title, 17.sp, FontWeight.SemiBold)
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                for (g in groups) MenuItem(g.name, false, lead = { FIcon(Icon.Folder, c.fg2, 16.dp) }) { onMove(g.id) }
            }
            BarButton(s.t("ui-cancel"), primary = false, modifier = Modifier.fillMaxWidth(), onClick = onCancel)
        }
    }
}

/** ui-delete-server-q, shaped like the group's delete dialog. */
@Composable
private fun DeleteServerDialog(name: String, onCancel: () -> Unit, onDelete: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val q = s.t("ui-delete-server-q", "name" to name)
    androidx.compose.ui.window.Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(20.dp))
                .background(c.bg.copy(alpha = 0.9f), RoundedCornerShape(20.dp)).padding(20.dp).semantics { paneTitle = q },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FText(q, 17.sp, FontWeight.SemiBold)
            DangerButton(s.t("ui-ed-delete"), onDelete)
            BarButton(s.t("ui-cancel"), primary = false, modifier = Modifier.fillMaxWidth(), onClick = onCancel)
        }
    }
}

/** A TCP connect or ICMP echo that answered: the server is up, which says less than a request through it. */
private fun partial(l: Latency) = l.ms != null && (l.method == "TcpConnect" || l.method == "Icmp")

/** A row's latency: ms coloured by speed (a darker shade, tagged `TCP*` / `ICMP*`, for a partial test), or why none. */
@Composable
private fun LatencyResult(l: Latency, s: Strings) {
    val c = Foxy.colors
    val na = l.method == net.foxynet.foxy.app.NOT_MEASURABLE
    val ms = l.ms
    val col = when { na -> c.muted; ms == null -> c.err; ms < 150 -> c.ok; ms < 400 -> c.warn; else -> c.err }
    if (ms == null || !partial(l)) {
        FText(when { na -> s.t("ui-lat-na"); l.engineFailed -> s.t("ui-lat-engine-failed"); ms == null -> s.t("ui-lat-timeout"); else -> s.num(ms.toString()) + " " + s.t("ui-unit-ms") }, 12.sp, FontWeight.SemiBold, color = col, tabular = true)
        return
    }
    val tag = s.t(if (l.method == "Icmp") "ui-lat-tag-icmp" else "ui-lat-tag-tcp")
    val dark = androidx.compose.ui.graphics.lerp(col, Color.Black, 0.25f)
    Row(
        Modifier.clearAndSetSemantics { contentDescription = s.t("ui-lat-partial-a11y", "ms" to s.num(ms.toString()), "method" to tag) },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FText("$tag*", 10.sp, FontWeight.SemiBold, color = dark, modifier = Modifier.clip(RoundedCornerShape(4.dp)).border(1.dp, dark, RoundedCornerShape(4.dp)).padding(horizontal = 3.dp))
        FText(s.num(ms.toString()) + " " + s.t("ui-unit-ms"), 12.sp, FontWeight.SemiBold, color = dark, tabular = true)
    }
}

/**
 * A server row that swipes: left (physical, in both directions of text) runs [onPing], right
 * runs [onShare]; the row springs back. Both are also accessibility actions (a swipe alone fails WCAG 2.5.7), and
 * a long press (the second argument [content] gets) opens a menu with both, titled [name], plus Move and Delete when [onMove] / [onDelete] are set.
 */
@Composable
private fun SwipeRow(name: String, pingLabel: String, shareLabel: String, canPing: Boolean, onPing: () -> Unit, onShare: () -> Unit, onDelete: (() -> Unit)?, onMove: (() -> Unit)?, content: @Composable (Modifier, () -> Unit) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val view = androidx.compose.ui.platform.LocalView.current
    var menu by remember { mutableStateOf(false) }
    // a plain state, set synchronously per drag delta: launched snaps would land after (and cancel) the spring back
    var dx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val limit = with(LocalDensity.current) { 96.dp.toPx() }
    Box(Modifier.fillMaxWidth()) {
        if (dx != 0f) Box(Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)).background(c.flat).padding(horizontal = 20.dp)) {
            if (dx > 0) FIcon(Icon.Share, if (dx > limit * 0.6f) c.fg else c.muted, 18.dp, modifier = Modifier.align(AbsoluteAlignment.CenterLeft))
            else FIcon(Icon.Bolt, if (-dx > limit * 0.6f) c.fg else c.muted, 18.dp, modifier = Modifier.align(AbsoluteAlignment.CenterRight))
        }
        content(
            Modifier.absoluteOffset { IntOffset(dx.roundToInt(), 0) }
                // opaque only while moved, so the hint under it doesn't show through
                .then(if (dx != 0f) Modifier.clip(RoundedCornerShape(12.dp)).background(c.bg) else Modifier)
                .draggable(
                    rememberDraggableState { d -> dx = (dx + d).coerceIn(-limit, limit) },
                    Orientation.Horizontal,
                    onDragStopped = {
                        if (dx <= -limit * 0.6f) onPing() else if (dx >= limit * 0.6f) onShare()
                        androidx.compose.animation.core.animate(dx, 0f) { v, _ -> dx = v }
                    },
                )
                .semantics {
                    customActions = listOfNotNull(
                        CustomAccessibilityAction(pingLabel) { onPing(); true }, CustomAccessibilityAction(shareLabel) { onShare(); true },
                        onMove?.let { m -> CustomAccessibilityAction(s.t("ui-act-move") + " · " + name) { m(); true } },
                        onDelete?.let { d -> CustomAccessibilityAction(s.t("ui-act-delete") + " · " + name) { d(); true } },
                    )
                },
        ) { view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); menu = true }
        if (menu) FilterMenu(name, true, { menu = false }) {
            ActionItem(Icon.Bolt, s.t("ui-test-latency"), canPing) { menu = false; onPing() }
            ActionItem(Icon.Share, s.t("ui-share")) { menu = false; onShare() }
            onMove?.let { m -> ActionItem(Icon.Folder, s.t("ui-act-move")) { menu = false; m() } }
            onDelete?.let { d -> ActionItem(Icon.Trash, s.t("ui-act-delete"), tint = c.err) { menu = false; d() } }
        }
    }
}

/** One action row of a [FilterMenu] (a server row's long-press menu): an icon and a label. */
@Composable
private fun ActionItem(icon: Icon, label: String, enabled: Boolean = true, tint: Color? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FIcon(icon, tint ?: Foxy.colors.fg2, 16.dp)
        FText(label, 13.sp, FontWeight.Medium, color = tint ?: Foxy.colors.fg)
    }
}

/** A small indeterminate spinner (a test or an update running). */
@Composable
internal fun Spinner(color: Color, label: String, size: Dp = 16.dp) =
    androidx.compose.material3.CircularProgressIndicator(Modifier.size(size).semantics { contentDescription = label }, color = color, strokeWidth = 2.dp)

/** Where a row's latency goes while its test runs: a softly pulsing bar. */
@Composable
private fun LatencyPlaceholder(label: String) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "lat-ph")
    val a by t.animateFloat(0.35f, 0.9f, androidx.compose.animation.core.infiniteRepeatable(tween(700), androidx.compose.animation.core.RepeatMode.Reverse), label = "lat-ph-a")
    Box(Modifier.size(width = 40.dp, height = 12.dp).alpha(a).clip(RoundedCornerShape(6.dp)).background(Foxy.colors.raised).semantics { contentDescription = label })
}

/** core's `LatencyMethod` to the catalog key suffix (`ui-lat-*`), in menu order. */
private val LAT_METHODS = listOf("TcpConnect" to "tcp", "Icmp" to "icmp", "RealDelay" to "http")
private val SORTS = listOf("provider", "lat-up", "lat-down", "name-up", "name-down", "load-up")

/** The group's servers after the filters and the sort; untested or failed servers sort last both ways. */
internal fun visibleRows(rows: List<Server>, proto: String, cc: String, sort: String, latency: Map<Long, Latency>): List<Server> {
    val v = rows.filter { (proto.isEmpty() || it.protocol == proto) && (cc.isEmpty() || it.country == cc) }
    fun ms(s: Server) = latency[s.id]?.ms
    return when (sort) {
        "lat-up" -> v.sortedBy { ms(it) ?: Long.MAX_VALUE }
        "lat-down" -> v.sortedBy { ms(it)?.let { m -> -m } ?: Long.MAX_VALUE }
        "name-up" -> v.sortedBy { it.name.lowercase() }
        "name-down" -> v.sortedByDescending { it.name.lowercase() }
        "load-up" -> v.sortedBy { it.display.load ?: Int.MAX_VALUE }
        else -> v
    }
}

/** A filter-row control: a select showing [value] (flexible width), or a 40dp [icon] square; [menu] drops under it while [open]. */
@Composable
private fun FilterControl(label: String, value: String?, icon: Icon?, open: Boolean, marked: Boolean, modifier: Modifier, tint: Color = Foxy.colors.fg2, onClick: () -> Unit, menu: @Composable () -> Unit) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(12.dp)
    Box(modifier) {
        Row(
            Modifier.height(40.dp).then(if (value == null) Modifier.width(40.dp) else Modifier.fillMaxWidth()).flat(c, shape)
                .then(if (open || marked) Modifier.border(1.dp, c.fg, shape) else Modifier)
                .clickable(role = if (value != null) Role.DropdownList else Role.Button, onClick = onClick)
                .semantics { contentDescription = if (value != null) "$label: $value" else label }
                .padding(horizontal = if (value != null) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (value != null) Arrangement.spacedBy(4.dp) else Arrangement.Center,
        ) {
            if (value != null) {
                FText(value, 13.sp, maxLines = 1, modifier = Modifier.weight(1f).clearAndSetSemantics { })
                FIcon(Icon.ChevronDown, c.fg2, 12.dp)
            } else if (icon != null) FIcon(icon, tint, 15.dp)
        }
        if (open) menu()
    }
}

/** A drop-down menu under its control ([end]: aligned to the control's end edge; the selects hide the [title] heading); solid, since a popup window can't blur. */
@Composable
internal fun FilterMenu(title: String, end: Boolean, onDismiss: () -> Unit, showTitle: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(12.dp)
    val dy = with(LocalDensity.current) { 44.dp.roundToPx() }
    Popup(if (end) Alignment.TopEnd else Alignment.TopStart, IntOffset(0, dy), onDismiss, PopupProperties(focusable = true)) {
        Column(
            Modifier.widthIn(min = 200.dp, max = 280.dp).heightIn(max = 360.dp).shadow(12.dp, shape).clip(shape).background(c.bg).border(1.dp, c.border, shape)
                .verticalScroll(rememberScrollState()).padding(6.dp).selectableGroup().semantics { paneTitle = title },
        ) {
            if (showTitle) FText(title, 11.sp, color = c.muted, modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 4.dp))
            content()
        }
    }
}

/** One radio row of a [FilterMenu]: optional [lead] (a flag), label, optional [hint] under it, a check when [on]. */
@Composable
internal fun MenuItem(label: String, on: Boolean, hint: String? = null, enabled: Boolean = true, lead: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val c = Foxy.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(6.dp)).then(if (on) Modifier.background(c.flat) else Modifier)
            .selectable(on, enabled = enabled, role = Role.RadioButton, onClick = onClick).alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        lead?.invoke()
        Column(Modifier.weight(1f)) {
            FText(label, 13.sp, FontWeight.Medium)
            if (hint != null) FText(hint, 11.sp, color = c.muted)
        }
        if (on) FIcon(Icon.Check, c.fg, 14.dp)
    }
}

/**
 * A select (flat field, 48dp): the picked option's label (and [lead], a flag) with a chevron; the options drop
 * under it in a [FilterMenu]. [extra] adds rows after the options (the server sheet's "New group").
 */
@Composable
fun Dropdown(
    label: String, options: List<Pair<String, String>>, selected: String?, modifier: Modifier = Modifier.fillMaxWidth(),
    lead: (@Composable (String) -> Unit)? = null, extra: @Composable ColumnScope.(close: () -> Unit) -> Unit = {}, onPick: (String) -> Unit,
) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(12.dp)
    var open by remember { mutableStateOf(false) }
    val value = options.firstOrNull { it.first == selected }?.second ?: ""
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).flat(c, shape).then(if (open) Modifier.border(1.dp, c.fg, shape) else Modifier)
                .clickable(role = Role.DropdownList) { open = !open }
                .semantics { contentDescription = "$label: $value" }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selected != null) lead?.invoke(selected)
            FText(value, 14.sp, FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f).clearAndSetSemantics { })
            FIcon(Icon.ChevronDown, c.fg2, 14.dp)
        }
        if (open) FilterMenu(label, false, { open = false }, showTitle = false) {
            for ((v, l) in options) MenuItem(l, v == selected, lead = lead?.let { { it(v) } }) { open = false; onPick(v) }
            extra { open = false }
        }
    }
}

/** A country flag (flag-icons, 4:3, rounded 3dp, thin line); the code chip when there is none. */
@Composable
fun Flag(cc: String, s: Strings, width: Dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bmp = remember(cc) { FlagCache.get(ctx, cc) }
    if (bmp == null) { CodeChip(cc, Modifier.width(width + 8.dp)); return }
    androidx.compose.foundation.Image(
        bmp, s.country(cc),
        Modifier.width(width).aspectRatio(4f / 3f).clip(RoundedCornerShape(3.dp))
            .border(1.dp, Foxy.colors.line, RoundedCornerShape(3.dp)),
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
    )
}

object FlagCache {
    private val map = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<androidx.compose.ui.graphics.ImageBitmap>>()

    fun get(ctx: android.content.Context, cc: String): androidx.compose.ui.graphics.ImageBitmap? {
        val code = cc.lowercase()
        if (code.length != 2) return null
        return map.getOrPut(code) {
            java.util.Optional.ofNullable(runCatching {
                ctx.assets.open("flags/$code.webp").use { android.graphics.BitmapFactory.decodeStream(it) }.asImageBitmap()
            }.getOrNull())
        }.orElse(null)
    }
}

