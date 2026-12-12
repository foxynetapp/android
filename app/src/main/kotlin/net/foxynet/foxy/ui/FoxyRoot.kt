package net.foxynet.foxy.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.foxynet.foxy.FoxyApp
import net.foxynet.foxy.Log
import net.foxynet.foxy.logged
import uniffi.foxy.redactLog
import net.foxynet.foxy.app.Conn
import net.foxynet.foxy.ui.theme.FoxyColors
import net.foxynet.foxy.ui.theme.FoxyTheme
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.foxyBackground

/**
 * The single panel: the main screen with sheets over it. Phones fill the window; at 600dp and
 * wider a centred 400dp column with the background full-bleed.
 */
@Composable
fun FoxyRoot(app: FoxyApp, shared: MutableState<String?>) {
    val ctx = LocalContext.current
    val store = app.store
    val state by store.state.collectAsState()
    val s by store.strings.collectAsState()
    var sheet by remember { mutableStateOf<String?>(null) }
    var addText by remember { mutableStateOf("") }
    var addStep by remember { mutableStateOf(AddStep.Menu) }
    var editTarget by remember { mutableStateOf<EditTarget?>(null) }
    var settingsQuery by remember { mutableStateOf("") }
    var groupTarget by remember { mutableStateOf<Long?>(null) }
    // a server swiped right in the server sheet (null: the main card's server); its Share closes back to the list
    var shareTarget by remember { mutableStateOf<net.foxynet.foxy.app.Server?>(null) }
    var shareGroup by remember { mutableStateOf<net.foxynet.foxy.app.Group?>(null) }
    // Settings' root scroll survives its drill pages and the Android pages it opens; a fresh open starts at the top
    var settingsScroll by remember { mutableStateOf(androidx.compose.foundation.ScrollState(0)) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) store.connectGranted(ctx)
    }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val scope = rememberCoroutineScope()
    val logHosts = state.servers.values.flatten().map { it.host }.filter { it.isNotEmpty() }.distinct()
    // Export logs: both log files, oldest first, every line redacted as the viewer shows it, to a file the user picks
    val saveLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    Log.i("log", "export")
                    val text = Log.text()
                    ctx.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { w ->
                        text.lineSequence().filter { it.isNotEmpty() }.forEach { w.appendLine(redactLog(it, logHosts)) }
                    }
                }.logged("log", "export")
            }
            Toast.makeText(ctx, r.fold({ s.t("ui-sh-saved") }, { it.message.orEmpty() }), Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(shared.value) { shared.value?.let { addText = it; addStep = AddStep.Menu; sheet = "add"; shared.value = null } }
    val loginState by store.login.state.collectAsState()
    // the browser came back while the Add sheet was closed: show the login finishing
    LaunchedEffect(loginState) {
        if (loginState == net.foxynet.foxy.app.LoginUi.Finishing && sheet != "add") { addText = ""; addStep = AddStep.Login; sheet = "add" }
    }
    val usubActions = object : UsubActions {
        override fun loginAgain(group: Long) {
            store.login.start("", group, state.group(group)?.name.orEmpty())
            addText = ""; addStep = AddStep.Login; sheet = "add"
        }
        override fun acceptKey(group: Long) { store.acceptNewKey(group) }
        override fun undoMove(group: Long) { store.undoMove(group) }
        override fun dismiss(group: Long, id: String) { store.dismissAnnouncement(group, id) }
        override fun open(url: String) = openBrowser(ctx, url)
        override fun refresh(group: Long) { store.refreshNow(group) }
    }

    // Blur needs RenderEffect (Android 12); below it the solid tokens. Phones too
    // slow for the blur get them too, measured on the first frames and remembered (GlassBudget).
    val blurs = Build.VERSION.SDK_INT >= 31
    var tooSlow by remember { mutableStateOf(net.foxynet.foxy.ui.theme.GlassBudget.tooSlow(ctx)) }
    androidx.compose.runtime.DisposableEffect(tooSlow) {
        val act = ctx as? Activity
        val stop = if (blurs && !tooSlow && act != null) net.foxynet.foxy.ui.theme.GlassBudget.watch(act) { tooSlow = true } else ({})
        onDispose { stop() }
    }
    val solid = !blurs || tooSlow
    var theme by remember { mutableStateOf("System") }
    val dark = when (theme) { "Dark" -> true; "Light" -> false; else -> isSystemInDarkTheme() }
    val colors = if (dark) FoxyColors.dark(solid) else FoxyColors.light(solid)
    val haze = rememberHazeState()
    val actions = object : MainActions {
        override fun toggle() = if (!store.toggleAllowed()) Unit else when (state.session.conn) {
            is Conn.Connected, is Conn.Connecting -> store.disconnect(ctx)
            else -> {
                // asked at the first connect, where the VPN's notification starts to matter
                if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                store.connect(ctx) { consent.launch(it) }
            }
        }
        override fun openServers() { sheet = "servers" }
        override fun openAdd(kind: String?) {
            addStep = when (kind) { "paste" -> AddStep.Paste; "qr" -> AddStep.Qr; "file" -> AddStep.File; "manual" -> AddStep.Manual; else -> AddStep.Menu }
            sheet = "add"
        }
        override fun openSettings() { settingsScroll = androidx.compose.foundation.ScrollState(0); sheet = "settings" }
        override fun openShare() { shareTarget = null; sheet = "share" }
        override fun openPalette() { sheet = "palette" }
        override fun openLog() { sheet = "log" }
        override fun exportLog() = saveLog.launch("foxy-log-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date()) + ".txt")
        override fun checkIp() = store.checkIp()
        override fun testPing() = store.testLatency(listOfNotNull(state.selected))
        override fun dns() = store.dns()
        override fun lanIp() = store.lanIp()
        override fun speedTest() = net.foxynet.foxy.app.SpeedTest(app.core)
    }
    FoxyTheme(colors) {
        CompositionLocalProvider(
            LocalStrings provides s,
            LocalLayoutDirection provides if (s.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().foxyBackground(colors)) {
                val wide = maxWidth >= 600.dp || maxWidth > maxHeight
                Box(if (wide) Modifier.align(Alignment.Center).width(400.dp).heightIn(max = 840.dp) else Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalHaze provides if (solid) null else haze) {
                        // the globe stops spinning under a sheet: each spin frame re-blurs every glass surface
                        CompositionLocalProvider(LocalGlobePaused provides (sheet != null)) {
                            MainScreen(state, s, actions, Modifier.hazeSource(haze)) { m ->
                                // a critical provider announcement is also a banner on the main view (never modal)
                                if (sheet == null) state.usub.entries.firstNotNullOfOrNull { (g, v) -> v.announcement?.takeIf { it.level == "Critical" }?.let { g to it } }
                                    ?.let { (g, a) -> CriticalBanner(g, a, usubActions, m) }
                            }
                        }
                        when (sheet) {
                            "add" -> AddSheet(
                                store.importer, store.login, addText, addStep, remember { store.protocols() },
                                onClose = { sheet = null; addText = "" },
                                onAdded = { store.reload(); sheet = null; addText = "" },
                                onManual = { editTarget = EditTarget.New(it); sheet = "editor" },
                            )
                            "servers" -> ServerSheet(state, s, groupTarget, usubActions, store.login.busy, onClose = { sheet = null }, onEdit = { editTarget = EditTarget.Existing(it.id); sheet = "editor" }, onGroup = { groupTarget = it; sheet = "group" }, latMethod = remember { store.latencyMethod() }, latChosen = remember { store.latencyChosen() }, onTest = { rows, m -> store.testLatency(rows, m) }, onStopTest = { store.stopLatency() },
                                onAdd = { addStep = AddStep.Menu; sheet = "add" }, onUpdate = { store.refreshNow(it) }, onShare = { shareTarget = it; sheet = "share" },
                                onShareGroup = { shareGroup = it; groupTarget = it.id; sheet = "groupshare" }, onDelete = { store.deleteServer(it.id) }, onMove = { sv, to -> store.moveServer(sv.id, to) }) { server ->
                                val conn = state.session.conn
                                val live = (conn as? Conn.Connected)?.server ?: (conn as? Conn.Connecting)?.server
                                store.select(server); sheet = null
                                // picking another server while connected moves the tunnel there (the service replaces
                                // its session), as the palette does; it never only changes the card
                                if (live != null && live != server.id) store.connect(ctx) { consent.launch(it) }
                            }
                            "editor" -> editTarget?.let { t ->
                                EditorSheet(app.core, t, { p, doc, g -> store.testDraft(p, doc, g) }, { protos -> state.servers.values.flatten().filter { it.protocol in protos }.map { it.id to it.name } },
                                    onClose = { sheet = null }) { store.reload(); sheet = null }
                            }
                            "group" -> GroupSheet(app.core, groupTarget, state.servers[groupTarget]?.size ?: 0, state.usub[groupTarget], usubActions, { store.logout(it) }, onClose = { sheet = "servers" },
                                onRefresh = { store.refreshNow(it) },
                                onDeleting = { keep -> if (!keep) store.endSessionUsing(state.servers[groupTarget].orEmpty().map { it.id }) }) { store.reload(); sheet = "servers" }
                            "share" -> (shareTarget ?: state.selected)?.let { ShareSheet(app.core, it, onClose = { sheet = if (shareTarget != null) "servers" else null; shareTarget = null }) }
                            "groupshare" -> shareGroup?.let { g -> GroupShareSheet(app.core, g, state.servers[g.id]?.size ?: 0, onClose = { sheet = "servers"; shareGroup = null }) }
                            "log" -> LogSheet(logHosts, onClose = { sheet = null })
                            "settings" -> SettingsSheet(app.core, onClose = { sheet = null }, onLanguage = { store.setLocale(it) }, onTheme = { theme = it }, openPerApp = { sheet = "perapp" }, openNotices = { sheet = "notices" }, initialQuery = settingsQuery, rootScroll = settingsScroll,
                                onRunChanged = { store.reconnectIfConnected(ctx) })
                            "palette" -> PaletteSheet(state, s, actions, onClose = { sheet = null; settingsQuery = "" },
                                onPick = { store.select(it); store.connect(ctx) { i -> consent.launch(i) } },
                                onLatency = { store.testLatency(state.servers.values.flatten()) },
                                onSettings = { settingsQuery = it; settingsScroll = androidx.compose.foundation.ScrollState(0); sheet = "settings" })
                            "notices" -> NoticesSheet(onClose = { sheet = "settings" })
                            "perapp" -> PerAppPage(onClose = { sheet = "settings" })
                            null -> {}
                            else -> SheetFrame(s.t("ui-not-built"), onClose = { sheet = null }) {}
                        }
                        if (state.askLanguage) LanguagePrompt(s) { store.setLocale(it) }
                        state.geoFailed?.let { GeoUpdateFailed(it, store::geoRetry, store::geoDefault, store::geoDismiss) }
                        state.geoToast?.let { GeoToastCard(it, s) }
                    }
                }
            }
        }
    }
}
