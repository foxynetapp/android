package net.foxynet.foxy.ui

import net.foxynet.foxy.logged
import android.content.ClipboardManager
import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.foxynet.foxy.app.Importer
import net.foxynet.foxy.app.LoginFlow
import net.foxynet.foxy.app.LoginUi
import net.foxynet.foxy.app.Usub
import net.foxynet.foxy.app.Preview
import net.foxynet.foxy.app.PreviewServer
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.FoxyColors
import net.foxynet.foxy.ui.theme.Fonts
import net.foxynet.foxy.ui.theme.flat

enum class AddStep { Menu, Paste, Qr, Receive, Send, File, Manual, Login }

private const val MAX_FILE = 4 shl 20

/**
 * The Add sheet: a menu, then paste (live preview of links, config text or a subscription
 * URL), QR, file (the system file picker) or manual (a protocol, then the editor). Nothing is stored until
 * the action button.
 */
@Composable
fun AddSheet(
    importer: Importer, login: LoginFlow, initialText: String, initialStep: AddStep, protocols: List<String>,
    onClose: () -> Unit, onAdded: (Long) -> Unit, onManual: (String) -> Unit,
) {
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // a receive code that opened Foxy (a stock camera on another device's QR) goes to Send to a device
    val receiveCode = initialText.trim().takeIf { it.startsWith("foxy://receive?") }
    var step by rememberSaveable { mutableStateOf(if (receiveCode != null) AddStep.Send else if (initialText.isNotBlank()) AddStep.Paste else initialStep) }
    var text by rememberSaveable { mutableStateOf(if (receiveCode != null) "" else initialText) }
    var fileName by rememberSaveable { mutableStateOf<String?>(null) }
    var fileSize by rememberSaveable { mutableStateOf(0L) }
    var fileError by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<Preview>(Preview.Empty) }
    var detecting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf<String?>(null) } // core's words for a refused subscription (a usub:// key, a status)
    var subName by rememberSaveable { mutableStateOf("") }
    var interval by rememberSaveable { mutableStateOf<Int?>(null) }
    var proto by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loginAddress by rememberSaveable { mutableStateOf("") }
    var loginLabel by rememberSaveable { mutableStateOf("") }
    val loginState by login.state.collectAsState()
    // a new subscription's provider geo files, downloading in the subscription card before the sheet closes
    var geoGroup by rememberSaveable { mutableStateOf<Long?>(null) }
    var geoUrls by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val geoState by importer.geo.collectAsState()
    val processing by importer.processing.collectAsState()
    val assets = java.io.File(ctx.filesDir, "assets")
    val cache = ctx.cacheDir
    // a previewed subscription's geo files download right away; closing the sheet without Add throws them away
    LaunchedEffect(preview) {
        if (geoGroup == null) geoUrls = withContext(Dispatchers.IO) { importer.prefetchGeo((preview as? Preview.Subscription)?.geo.orEmpty(), cache) }
    }
    LaunchedEffect(geoUrls) { importer.geoSheetOpen.value = geoUrls.isNotEmpty() }
    val added by androidx.compose.runtime.rememberUpdatedState(geoGroup != null)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            if (!added) importer.cancelPrefetch(cache)
            importer.geoSheetOpen.value = false
        }
    }
    LaunchedEffect(geoState, geoUrls, processing) {
        if (geoUrls.isNotEmpty() && geoUrls.all { geoState[it] == net.foxynet.foxy.app.GeoDl.Done } && processing == null) geoGroup?.let(onAdded)
    }
    // a login, or a login link pasted anywhere, lands on the login step
    LaunchedEffect(loginState) {
        (loginState as? LoginUi.Done)?.let { onAdded(it.group); login.reset() }
    }

    LaunchedEffect(text) {
        failed = false; reason = null
        if (text.isBlank()) { preview = Preview.Empty; return@LaunchedEffect }
        delay(300) // typing settles before a fetch
        if (Usub.isLogin(text.trim(), withContext(Dispatchers.IO) { importer.deepLink(text) })) {
            loginAddress = text.trim(); text = ""; login.reset(); step = AddStep.Login
            return@LaunchedEffect
        }
        detecting = true
        preview = runCatching { withContext(Dispatchers.IO) { importer.preview(text) } }.logged("import", "preview").getOrElse { e ->
            failed = true; reason = (e as? uniffi.foxy.FoxyException.Core)?.detail ?: e.message; Preview.NotRecognised
        }
        (preview as? Preview.Subscription)?.let { if (subName.isEmpty()) subName = it.title }
        detecting = false
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val (name, size, body) = withContext(Dispatchers.IO) {
                val meta = ctx.contentResolver.query(uri, null, null, null, null)?.use { cur ->
                    if (cur.moveToFirst()) cur.getString(cur.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) to cur.getLong(cur.getColumnIndexOrThrow(OpenableColumns.SIZE)) else null
                }
                val bytes = if ((meta?.second ?: 0) > MAX_FILE) null else runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
                Triple(meta?.first ?: uri.lastPathSegment.orEmpty(), meta?.second ?: (bytes?.size?.toLong() ?: 0), bytes)
            }
            fileName = name; fileSize = size
            fileError = when {
                size > MAX_FILE -> s.t("ui-file-too-big", "limit" to "4 MB")
                body == null || body.isEmpty() || body.any { it == 0.toByte() } -> s.t("ui-file-not-text")
                else -> null
            }
            text = if (fileError == null) body!!.decodeToString() else ""
        }
    }
    val title = s.t(when (step) { AddStep.Menu -> "ui-add-title"; AddStep.Paste -> "ui-add-paste"; AddStep.Qr -> "ui-add-qr"; AddStep.Receive -> "ui-add-receive"; AddStep.Send -> "ui-tx-title"; AddStep.File -> "ui-add-file"; AddStep.Manual -> "ui-add-manual"; AddStep.Login -> "ui-add-login" })
    // Back keeps what was pasted: the menu is one step up, not a reset.
    SheetFrame(title, onClose, fixedHeight = if (step == AddStep.Menu) 706.dp else 740.dp, back = if (step != AddStep.Menu) ({ step = AddStep.Menu }) else null) {
        if (step == AddStep.Send) { SendToDevice(null, "", onClose, receiveCode); return@SheetFrame }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 12.dp)) {
            when (step) {
                AddStep.Menu -> Menu { step = it; if (it == AddStep.File && fileName == null) pick.launch(arrayOf("*/*")); if (it == AddStep.Login) login.reset() }
                AddStep.Paste -> PasteBox(text, { text = it }, detecting, preview, failed)
                AddStep.File -> if (fileName == null) DropZone { pick.launch(arrayOf("*/*")) }
                    else FileCard(fileName!!, fileSize, preview, fileError) { pick.launch(arrayOf("*/*")) }
                // a scanned code goes to Paste with its preview: nothing is imported without the Add button
                AddStep.Qr -> QrScanner(onText = { text = it; step = AddStep.Paste }) { step = AddStep.Paste }
                AddStep.Receive -> ReceivePane(onText = { text = it; step = AddStep.Paste })
                AddStep.Send -> {}
                AddStep.Manual -> ManualGrid(protocols, proto) { proto = it }
                AddStep.Login -> LoginStep(loginState, loginAddress, { loginAddress = it; login.reset() }, loginLabel) { loginLabel = it }
            }
            if (step == AddStep.Paste || (step == AddStep.File && fileName != null && fileError == null)) {
                // a bare provider address reads as nothing else: offer to log in there
                val host = text.trim().takeIf { preview is Preview.NotRecognised && step == AddStep.Paste && Usub.looksLikeHost(it) }
                PreviewBody(preview, subName, { subName = it }, interval, { interval = it },
                    host?.let { h -> { loginAddress = h; text = ""; login.reset(); step = AddStep.Login } }, reason, geoUrls, geoState, geoGroup != null, processing)
            }
        }
        val count = when (val p = preview) { is Preview.Servers -> p.servers.size; is Preview.Subscription -> p.servers.size; else -> 0 }
        when (step) {
            AddStep.Paste, AddStep.File -> if (geoGroup != null) ActionBar {
                val failedUrls = geoUrls.filter { geoState[it] is net.foxynet.foxy.app.GeoDl.Failed }
                if (failedUrls.isEmpty()) BarButton(s.t("ui-geo-getting"), primary = true, enabled = false, modifier = Modifier.weight(1f)) {}
                else {
                    BarButton(s.t("ui-geo-use-default"), primary = false, modifier = Modifier.weight(1f)) {
                        scope.launch { withContext(Dispatchers.IO) { runCatching { importer.useDefaultGeo(failedUrls, assets) }.logged("import", "use default geo") } }
                    }
                    BarButton(s.t("ui-geo-retry"), primary = true, modifier = Modifier.weight(1f)) { importer.downloadGeo(failedUrls, assets) }
                }
            } else ActionBar {
                val failedUrls = geoUrls.filter { geoState[it] is net.foxynet.foxy.app.GeoDl.Failed }
                if (failedUrls.isNotEmpty() && !busy) BarButton(s.t("ui-geo-retry"), primary = false, modifier = Modifier.weight(1f)) {
                    scope.launch { withContext(Dispatchers.IO) { importer.prefetchGeo(geoUrls, cache) } }
                }
                // an empty box: the button pastes the clipboard first ("Paste from clipboard" → "Add x servers")
                val pasteFirst = step == AddStep.Paste && text.isBlank()
                val label = when {
                    busy -> s.t("ui-adding")
                    pasteFirst -> s.t("ui-paste-clipboard")
                    preview is Preview.Subscription -> s.t("ui-add-subscription")
                    count == 1 -> s.t("ui-add-one-server")
                    else -> s.t("ui-add-n-servers", "count" to s.num(count.toString()))
                }
                BarButton(label, primary = true, enabled = (count > 0 || pasteFirst) && !busy, modifier = Modifier.weight(1f)) {
                    if (pasteFirst) { text = clipboard(ctx); return@BarButton }
                    busy = true
                    scope.launch {
                        // without geo files to wait for, the rule sets are converted here (bundled files), before the sheet closes
                        val r = runCatching { withContext(Dispatchers.IO) { importer.add(text, subName, interval).also { if (geoUrls.isEmpty()) importer.convertSrs(it, assets) } } }.logged("import", "add")
                        busy = false
                        r.onSuccess { id ->
                            if (geoUrls.isEmpty()) onAdded(id)
                            else { geoGroup = id; importer.commitGeo(id, geoUrls, cache, assets) }
                        }.onFailure { failed = true }
                    }
                }
            }
            AddStep.Login -> ActionBar {
                when (val st = loginState) {
                    is LoginUi.Confirm -> BarButton(s.t("usub-login-continue"), primary = true, modifier = Modifier.weight(1f)) {
                        login.authorize(loginLabel)?.let { openBrowser(ctx, it) }
                    }
                    LoginUi.Waiting -> BarButton(s.t("ui-cancel"), primary = false, modifier = Modifier.weight(1f)) { login.cancel() }
                    LoginUi.Finishing, is LoginUi.Done -> BarButton(s.t("usub-login-finishing"), primary = true, enabled = false, modifier = Modifier.weight(1f)) {}
                    else -> BarButton(s.t(if (st is LoginUi.Failed) "usub-login-retry" else "usub-login-next"), primary = true,
                        enabled = (loginAddress.isNotBlank() || login.loggingInAgain) && st != LoginUi.Checking, modifier = Modifier.weight(1f)) {
                        // "Log in again" retries for its own subscription; otherwise what the field says
                        if (login.loggingInAgain) login.retry() else login.start(loginAddress)
                    }
                }
            }
            AddStep.Manual -> ActionBar {
                BarButton(proto?.let { s.t("ui-proto-continue", "protocol" to protocolLabel(s, it)) } ?: s.t("ui-proto-choose"), primary = true,
                    enabled = proto != null, modifier = Modifier.weight(1f)) { proto?.let(onManual) }
            }
            else -> {}
        }
    }
}

private fun clipboard(ctx: Context): String =
    ctx.getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()

@Composable
private fun Menu(go: (AddStep) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    FText(s.t("ui-add-intro"), 13.sp, color = c.muted, lineHeight = 19.sp, modifier = Modifier.padding(bottom = 10.dp))
    val rows = listOf(
        Triple(Icon.Paste, "ui-add-paste", AddStep.Paste), Triple(Icon.Qr, "ui-add-qr", AddStep.Qr), Triple(Icon.Device, "ui-add-receive", AddStep.Receive),
        Triple(Icon.File, "ui-add-file", AddStep.File), Triple(Icon.Pencil, "ui-add-manual", AddStep.Manual),
        Triple(Icon.Key, "ui-add-login", AddStep.Login),
    )
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for ((icon, key, st) in rows) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { go(st) }.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(40.dp).flat(c, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { FIcon(icon, c.fg, 18.dp) }
                Column(Modifier.weight(1f)) {
                    FText(s.t(key), 14.sp, FontWeight.SemiBold)
                    FText(s.t(when (key) { "ui-add-paste" -> "ui-add-paste-menu-hint"; "ui-tx-title" -> "ui-add-send-hint"; else -> "$key-hint" }), 12.sp, color = c.muted)
                }
                FIcon(if (s.rtl) Icon.ChevronLeft else Icon.ChevronRight, c.muted, 16.dp)
            }
        }
    }
}

@Composable
private fun PasteBox(text: String, onText: (String) -> Unit, detecting: Boolean, preview: Preview, failed: Boolean) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val label = s.t("ui-paste-label")
    FText(label, 12.sp, FontWeight.SemiBold, color = c.fg2, modifier = Modifier.padding(bottom = 6.dp))
    BasicTextField(
        text, onText,
        Modifier.fillMaxWidth().heightIn(min = 104.dp).clip(RoundedCornerShape(12.dp)).background(c.field)
            .border(1.dp, c.fieldBorder, RoundedCornerShape(12.dp)).padding(12.dp).semantics { contentDescription = label },
        textStyle = TextStyle(color = c.fg, fontSize = 12.sp, fontFamily = Fonts.mono, lineHeight = 18.sp),
        // links carry UUIDs and passwords: no autocorrect, no keyboard learning
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        cursorBrush = SolidColor(c.fg),
        decorationBox = { inner -> Box { if (text.isEmpty()) FText(s.t("ui-add-paste-menu-hint"), 12.sp, color = c.muted, mono = true); inner() } },
    )
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val (status, color) = when {
            failed -> s.t("ui-paste-unknown") to c.err
            detecting -> s.t("ui-paste-detecting") to c.muted
            preview is Preview.Subscription -> s.t("ui-paste-sub-found", "count" to s.num(preview.servers.size.toString())) to c.ok
            preview is Preview.Servers && preview.servers.size == 1 -> s.t("ui-paste-link-one", "proto" to protocolLabel(s, preview.servers[0].protocol)) to c.ok
            preview is Preview.Servers -> s.t("ui-paste-links-found", "count" to s.num(preview.servers.size.toString()), "servers" to s.num(preview.servers.size.toString())) to c.ok
            preview is Preview.NotRecognised -> s.t("ui-paste-unknown") to c.err
            else -> s.t("ui-paste-waiting") to c.muted
        }
        FText(status, 12.sp, FontWeight.SemiBold, color = color, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun PreviewBody(
    preview: Preview, subName: String, onName: (String) -> Unit, interval: Int?, onInterval: (Int?) -> Unit, onLogin: (() -> Unit)? = null,
    reason: String? = null, geoUrls: List<String> = emptyList(), geoState: Map<String, net.foxynet.foxy.app.GeoDl> = emptyMap(), added: Boolean = false,
    processing: Pair<Int, Int>? = null,
) {
    val c = Foxy.colors
    val s = LocalStrings.current
    when (preview) {
        is Preview.Subscription -> Column(Modifier.padding(top = 14.dp).fillMaxWidth().flat(c, RoundedCornerShape(16.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(c.raised), contentAlignment = Alignment.Center) {
                    FText(preview.title.take(1).uppercase(), 14.sp, FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f)) {
                    FText(preview.title, 14.sp, FontWeight.SemiBold, maxLines = 1)
                    FText(preview.host, 11.sp, color = c.muted, mono = true, maxLines = 1)
                }
                FText(s.t("ui-sub-badge"), 11.sp, FontWeight.SemiBold, color = c.ok)
            }
            // a usub:// link: the host it fetched from and the key the body had to be signed by
            preview.fingerprint?.let { fp ->
                FText(s.t("usub-import-from", "host" to preview.host), 12.sp, FontWeight.SemiBold, color = c.fg2)
                FText(s.t("usub-import-key", "fp" to "").trim(), 11.sp, color = c.muted)
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                    FText(fp, 11.sp, color = c.muted, mono = true)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Stat(s.t("ui-sub-servers"), s.num(preview.servers.size.toString()))
                Stat(s.t("ui-sub-data-left"), preview.dataLeft?.let { s.t("ui-gb", "n" to s.num("%.1f".format(it / 1e9))) } ?: "—")
                Stat(s.t("ui-sub-expires"), preview.expiresDays?.let { s.t("ui-days", "count" to s.num(it.toString())) } ?: "—")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (p in preview.protocols) ProtoPill(protocolLabel(s, p))
            }
            FText(s.t("ui-sub-name"), 12.sp, FontWeight.SemiBold, color = c.fg2)
            TextBox(subName, s.t("ui-sub-name")) { onName(it) }
            FText(s.t("ui-sub-update"), 12.sp, FontWeight.SemiBold, color = c.fg2)
            val options = listOf<Pair<Int?, String>>(null to "ui-update-provider", 1 to "ui-update-hourly", 6 to "ui-update-6h", 24 to "ui-update-daily", 0 to "ui-update-manual")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((h, key) in options) {
                    // the provider's own interval when it sent one, else "Provider's schedule"
                    val label = if (h != null) s.t(key) else preview.updateHours?.let { s.t(key, "hours" to s.num(it.toString())) } ?: s.t("ui-update-default")
                    Chip(label, interval == h) { onInterval(h) }
                }
            }
            if (geoUrls.isNotEmpty()) GeoDownloads(geoUrls, geoState, added, processing)
        }
        is Preview.Servers -> {
            Column(Modifier.padding(top = 14.dp).fillMaxWidth().flat(c, RoundedCornerShape(16.dp))) {
                preview.servers.take(50).forEachIndexed { i, sv ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.fieldBorder))
                    ServerPreviewRow(sv)
                }
            }
            if (preview.servers.size > 50) FText("+ ${s.num((preview.servers.size - 50).toString())}", 12.sp, color = c.muted, modifier = Modifier.padding(top = 6.dp))
            FText(s.t("ui-links-later"), 12.sp, color = c.muted, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Preview.NotRecognised -> Column(Modifier.padding(top = 14.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.errSoft).padding(14.dp)) {
            FText(s.t("ui-paste-unknown-title"), 13.sp, FontWeight.SemiBold, color = c.err)
            FText(reason ?: s.t("ui-paste-unknown-body"), 12.sp, color = c.fg2, lineHeight = 17.sp)
            onLogin?.let { TextLink(s.t("ui-add-login"), Modifier.padding(top = 6.dp), onClick = it) }
        }
        Preview.Empty -> {}
    }
}

/** The subscription card's provider routing files. */
@Composable
private fun GeoDownloads(urls: List<String>, state: Map<String, net.foxynet.foxy.app.GeoDl>, added: Boolean, processing: Pair<Int, Int>?) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val mb = { b: Long -> s.num("%.1f".format(b / 1048576.0)) }
    Box(Modifier.fillMaxWidth().height(1.dp).background(c.fieldBorder))
    FText(s.t("ui-geo-title"), 12.sp, FontWeight.SemiBold, color = c.fg2, modifier = Modifier.semantics { heading() })
    var failure: Pair<String, String>? = null
    for (u in urls) {
        val file = u.substringAfterLast('/').substringBefore('?').ifEmpty { u }
        val st = state[u] ?: net.foxynet.foxy.app.GeoDl.Waiting
        if (st is net.foxynet.foxy.app.GeoDl.Failed && failure == null) failure = file to st.why
        val fraction = when (st) {
            is net.foxynet.foxy.app.GeoDl.Running -> if (st.total > 0) (st.read.toFloat() / st.total).coerceIn(0f, 1f) else null
            net.foxynet.foxy.app.GeoDl.Done, net.foxynet.foxy.app.GeoDl.Fetched -> 1f
            else -> 0f
        }
        val label = when (st) {
            net.foxynet.foxy.app.GeoDl.Waiting -> s.t("ui-geo-waiting")
            net.foxynet.foxy.app.GeoDl.Done, net.foxynet.foxy.app.GeoDl.Fetched -> s.t("ui-geo-done")
            is net.foxynet.foxy.app.GeoDl.Failed -> s.t("ui-geo-retry")
            is net.foxynet.foxy.app.GeoDl.Running -> if (st.total > 0) s.t("ui-geo-mb", "done" to mb(st.read), "total" to mb(st.total)) + " · " + s.num("${(fraction!! * 100).toInt()}") + "%"
                else s.t("ui-geo-mb", "done" to mb(st.read), "total" to "?")
        }
        GeoBar(file, mono = true, if (st is net.foxynet.foxy.app.GeoDl.Failed) "" else label, fraction ?: 0f,
            if (st is net.foxynet.foxy.app.GeoDl.Failed) c.err else FoxyColors.ConnectedBorder)
    }
    // the rule sets converted from the files once they are in after Add: listed from the start, "Waiting" till then
    // idle counts as done only once every file is in (a failed download leaves it waiting)
    val p = processing
    val allIn = urls.all { state[it] == net.foxynet.foxy.app.GeoDl.Done || state[it] == net.foxynet.foxy.app.GeoDl.Fetched }
    val label = when {
        !added -> s.t("ui-geo-waiting")
        p == null -> if (allIn) s.t("ui-geo-done") else s.t("ui-geo-waiting")
        p.second < 0 -> s.t("ui-geo-waiting")
        else -> s.num("${p.first}/${p.second}")
    }
    val fraction = when { !added -> 0f; p == null -> if (allIn) 1f else 0f; p.second <= 0 -> 0f; else -> p.first.toFloat() / p.second }
    GeoBar(s.t("ui-geo-processing"), mono = false, label, fraction, FoxyColors.ConnectedBorder)
    failure?.let { (file, why) ->
        FText(s.t("ui-geo-failed", "file" to file, "why" to why), 12.sp, color = c.err, lineHeight = 17.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
        if (added) FText(s.t("ui-geo-default-note"), 12.sp, color = c.muted, lineHeight = 17.sp)
    } ?: run { if (added) FText(s.t("ui-geo-close-note"), 12.sp, color = c.muted, lineHeight = 17.sp) }
}

/** One row of the subscription card's routing files: a title, a label and a progress bar. */
@Composable
private fun GeoBar(title: String, mono: Boolean, label: String, fraction: Float, bar: androidx.compose.ui.graphics.Color) {
    val c = Foxy.colors
    Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (mono) androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) {
                FText(title, 12.sp, color = c.fg, mono = true, maxLines = 1)
            } else FText(title, 12.sp, color = c.fg, maxLines = 1)
            Box(Modifier.weight(1f))
            FText(label, 11.sp, color = c.muted, tabular = true)
        }
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.fieldBorder)) {
            // no length from the server: an empty track with the MB count beside it
            Box(Modifier.fillMaxWidth(fraction).height(4.dp).clip(RoundedCornerShape(2.dp)).background(bar))
        }
    }
}

@Composable
private fun ProtoPill(text: String) {
    val c = Foxy.colors
    FText(text, 11.sp, FontWeight.SemiBold, color = c.fg2,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).border(1.dp, c.fieldBorder, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
}

@Composable
private fun Stat(k: String, v: String) {
    val c = Foxy.colors
    Column { FText(k, 11.sp, color = c.muted); FText(v, 14.sp, FontWeight.SemiBold, tabular = true) }
}

@Composable
private fun ServerPreviewRow(sv: PreviewServer) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 8.dp).semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Flag(sv.country.orEmpty(), s, 22.dp)
        Column(Modifier.weight(1f)) {
            FText(sv.name, 14.sp, FontWeight.SemiBold, maxLines = 1)
            if (sv.addr.isNotEmpty()) FText(sv.addr, 11.sp, color = c.muted, mono = true, maxLines = 1)
        }
        ProtoPill(protocolLabel(s, sv.protocol))
    }
}

@Composable
private fun DropZone(choose: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Column(
        Modifier.fillMaxWidth().heightIn(min = 260.dp).drawBehind {
            drawRoundRect(c.border, cornerRadius = CornerRadius(14.dp.toPx()), style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))))
        }.padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
    ) {
        FIcon(Icon.FileUp, c.muted, 32.dp)
        FText(s.t("ui-add-file-hint"), 13.sp, color = c.fg2)
        BarButton(s.t("ui-file-choose"), primary = true, onClick = choose)
    }
    FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (t in listOf(".conf", ".ovpn", ".json", ".yaml", ".mobileconfig", ".sswan", ".vpn", ".xml", ".txt")) ProtoPill(t)
    }
}

@Composable
private fun FileCard(name: String, size: Long, preview: Preview, error: String?, change: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Row(Modifier.fillMaxWidth().flat(c, RoundedCornerShape(16.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(40.dp).flat(c, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { FIcon(Icon.File, c.fg, 18.dp) }
        Column(Modifier.weight(1f)) {
            FText(name, 14.sp, FontWeight.SemiBold, maxLines = 1)
            val servers = (preview as? Preview.Servers)?.servers.orEmpty()
            val sizeText = if (size >= 1024) s.num("%.1f".format(size / 1024.0)) + " KB" else s.num(size.toString()) + " B"
            FText(error ?: s.t("ui-file-summary", "size" to sizeText, "protocol" to (servers.firstOrNull()?.let { protocolLabel(s, it.protocol) } ?: "—"),
                "count" to s.num(servers.size.toString())), 12.sp, color = if (error != null) c.err else c.muted)
        }
        TextLink(s.t("ui-file-change"), onClick = change)
    }
}

/** Create manually: protocols in three groups, two columns, then Continue. */
@Composable
private fun ManualGrid(protocols: List<String>, picked: String?, onPick: (String) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val groups = listOf(
        "ui-proto-proxy" to listOf("vless" to "Reality, XTLS, WS, gRPC", "vmess" to "WS, gRPC, TCP", "trojan" to "TLS, WS, gRPC",
            "shadowsocks" to "2022 and AEAD ciphers", "hysteria2" to "QUIC, port hopping", "tuic" to "QUIC, v5",
            "hysteria" to "QUIC v1, port hopping", "anytls" to "TLS with padding", "snell" to "v4 and v6, ShadowTLS", "naive" to "Chromium network stack",
            "socks" to "Username and password", "http" to "CONNECT proxy, TLS", "ssh" to "Port forwarding", "masque" to "CONNECT-IP, WARP"),
        "ui-proto-vpn" to listOf("wireguard" to "Fast, key based", "amneziawg" to "WireGuard with obfuscation", "openvpn" to "UDP or TCP, certificates",
            "openconnect" to "AnyConnect compatible", "tailscale" to "Exit node, Headscale", "tailcat" to "Relayed over DERP"),
        "ui-proto-system" to listOf("ikev2" to "Certificate or EAP", "l2tp" to "Pre-shared key", "sstp" to "Over HTTPS", "pptp" to "Legacy"),
    )
    FText(s.t("ui-proto-choose"), 13.sp, color = c.muted)
    // protocols Android can't run are left out, not greyed
    for ((gid, items) in groups.map { (g, l) -> g to l.filter { it.first !in net.foxynet.foxy.app.AppStore.NOT_ON_ANDROID } }) {
        FText(s.t(gid), 11.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.66.sp, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp).semantics { heading() })
        for (row in items.chunked(2)) Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((id, desc) in row) {
                val built = id in protocols
                val on = picked == id
                val green = FoxyColors.ConnectedBorder
                Column(
                    Modifier.weight(1f).heightIn(min = 58.dp).clip(RoundedCornerShape(12.dp))
                        .background(if (on) green.copy(alpha = 0.10f) else c.flat)
                        .border(1.dp, if (on) green.copy(alpha = 0.6f) else c.fieldBorder, RoundedCornerShape(12.dp))
                        .selectable(on, enabled = built, role = Role.RadioButton) { onPick(id) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    FText(protocolLabel(s, id), 14.sp, FontWeight.SemiBold, color = if (built) c.fg else c.muted)
                    FText(if (built) desc else "$desc · ${s.t("ui-not-built")}", 11.sp, color = c.muted, maxLines = 1)
                }
            }
            if (row.size == 1) Box(Modifier.weight(1f))
        }
    }
}
