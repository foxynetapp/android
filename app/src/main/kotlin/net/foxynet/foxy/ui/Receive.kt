package net.foxynet.foxy.ui

import android.app.Activity
import android.app.Application
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.foxynet.foxy.app.ReceiveServer
import net.foxynet.foxy.app.SendOutcome
import net.foxynet.foxy.app.Sender
import net.foxynet.foxy.ui.theme.Fonts
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.FoxyColors
import uniffi.foxy.ShareScanned
import uniffi.foxy.shareCode
import uniffi.foxy.shareFits
import uniffi.foxy.shareScanned
import java.net.InetSocketAddress

/**
 * The receiver behind [ReceivePane]. It outlives the activity being recreated (dark mode, font size, split
 * screen), so the code on screen stays the one that works; [stop] when the step goes away.
 */
class ReceiveModel(app: Application) : AndroidViewModel(app) {
    var server by mutableStateOf<ReceiveServer?>(null); private set
    var noLan by mutableStateOf(false); private set
    var expired by mutableStateOf(false); private set
    /** Text that arrived and isn't handed on yet. */
    var received by mutableStateOf<String?>(null)
    private var job: Job? = null

    /** A new code, unless one is already live. */
    fun start() { if (job?.isActive != true) restart() }

    fun restart() {
        stop()
        expired = false
        job = viewModelScope.launch {
            val srv = withContext(Dispatchers.IO) { runCatching { ReceiveServer(getApplication()) }.getOrNull() }
            noLan = srv == null
            server = srv ?: return@launch
            launch { // at expiry the socket closes, which ends await()
                while (System.currentTimeMillis() < srv.expiresMs) delay(1_000)
                srv.close()
            }
            val got = withContext(Dispatchers.IO) { srv.await() }
            if (got != null) received = got else expired = true
            coroutineContext.cancelChildren()
        }
    }

    /** Closes the sockets (await() then returns on its IO thread) and frees the multicast lock. */
    fun stop() {
        job?.cancel()
        job = null
        server?.close()
        server = null
    }

    override fun onCleared() = stop()
}

/**
 * Add › Receive from another device: a LAN-only receiver while this step is on screen.
 * What arrives goes to [onText] (the Paste step and its preview), so nothing is added without the Add button.
 */
@Composable
fun ReceivePane(onText: (String) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val model: ReceiveModel = viewModel()
    val server = model.server
    val noLan = model.noLan
    val expired = model.expired
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    DisposableEffect(Unit) {
        model.start()
        val activity = generateSequence(ctx) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
        onDispose { if (activity?.isChangingConfigurations != true) model.stop() }
    }
    LaunchedEffect(model.received) { model.received?.let { model.received = null; onText(it) } }
    LaunchedEffect(Unit) { // the countdown
        while (true) { now = System.currentTimeMillis(); delay(1_000) }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val srv = server
        if (noLan || srv == null) {
            if (noLan) {
                FIcon(Icon.Device, c.muted, 32.dp, modifier = Modifier.padding(top = 40.dp))
                FText(s.t("ui-rx-no-lan"), 15.sp, FontWeight.SemiBold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                FText(s.t("ui-rx-no-lan-hint"), 13.sp, color = c.muted)
                BarButton(s.t("ui-retry"), primary = false) { model.restart() }
            }
            return@Column
        }
        FText(s.t("ui-rx-how"), 13.sp, color = c.fg2, lineHeight = 19.sp, modifier = Modifier.fillMaxWidth())
        val m = remember(srv.qr) { qr(srv.qr) }
        if (m != null) QrCode(m, 240.dp, s.t("ui-rx-qr-label"), Modifier.alpha(if (expired) 0.18f else 1f))
        FText(s.t("ui-rx-or-open"), 12.sp, color = c.muted)
        // read digit by digit ("4 8 2 1 …"), not as one number
        val spoken = srv.shown.filter { it.isDigit() }.toList().joinToString(" ")
        // an LTR isolate: in an RTL paragraph the bidi algorithm would put the Persian groups in reverse order
        FText("⁦" + srv.shown + "⁩", 30.sp, FontWeight.Medium, mono = true,
            modifier = Modifier.alpha(if (expired) 0.18f else 1f).semantics { contentDescription = s.t("ui-rx-code-label", "code" to spoken) })
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (expired) c.muted else FoxyColors.ConnectedBorder))
            val left = ((srv.expiresMs - now).coerceAtLeast(0) / 1000).toInt()
            val status = if (expired) s.t("ui-rx-expired") else s.t("ui-rx-waiting", "time" to "%d:%02d".format(java.util.Locale.ROOT, left / 60, left % 60)) // English digits
            // only the expiry is announced, not each second of the countdown
            FText(status, 13.sp, FontWeight.SemiBold, color = if (expired) c.muted else c.fg,
                modifier = if (expired) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier)
        }
        if (expired) BarButton(s.t("ui-rx-new-code"), primary = true) { model.restart() }
        FText(s.t("ui-rx-same-wifi"), 12.sp, color = c.muted, lineHeight = 17.sp, modifier = Modifier.fillMaxWidth())
        FText(s.t("ui-rx-confirm"), 12.sp, color = c.muted, lineHeight = 17.sp, modifier = Modifier.fillMaxWidth())
    }
}

private sealed interface Tx {
    data object Pick : Tx
    data object NotCode : Tx
    data class Confirm(val to: ShareScanned) : Tx
    /** A typed code that didn't go: [why] is the message's string id. */
    data class NotFound(val why: String) : Tx
    data object Sent : Tx
    data class Failed(val to: ShareScanned, val unconfirmed: Boolean) : Tx
}

/**
 * Send to a device: scan another Foxy's receive code, or type the code it shows (Foxy
 * finds that device on the Wi-Fi). [text]: what to send (Share sheet); null = the user pastes it here (Add
 * menu). A scanned code asks first; a typed code sends at once (typing it is the intent). [scanned]: a receive
 * code that opened Foxy (a stock camera on the QR).
 */
@Composable
fun ColumnScope.SendToDevice(text: String?, name: String, onDone: () -> Unit, scanned: String? = null) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val sender = remember { Sender(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    var what by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<Int?>(null) }
    /** A send is running; the page it started from stays until the outcome replaces it. */
    var sending by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf<Tx>(scanned?.let { q -> shareScanned(q)?.let { Tx.Confirm(it) } ?: Tx.NotCode } ?: Tx.Pick) }
    val payload = (text ?: what).trim()
    val tooLong = payload.isNotEmpty() && !shareFits(payload)
    val looking = !sending && (step == Tx.Pick || step is Tx.NotFound || step == Tx.NotCode)
    // "1 Foxy device waiting on this Wi-Fi": probe every few seconds while the code can be typed
    LaunchedEffect(looking) {
        while (looking && isActive) {
            found = withContext(Dispatchers.IO) { sender.discover().size }
            delay(3_000)
        }
    }
    fun sendTo(to: ShareScanned) {
        if (sending) return
        sending = true
        scope.launch {
            val o = withContext(Dispatchers.IO) { sender.sendTo(InetSocketAddress(to.host, to.port.toInt()), to.code, payload) }
            step = if (o == SendOutcome.Sent) Tx.Sent else Tx.Failed(to, unconfirmed = o == SendOutcome.Unconfirmed)
            sending = false
        }
    }
    fun sendTyped() {
        val digits = shareCode(code) ?: return
        if (payload.isEmpty() || tooLong || sending) return
        sending = true
        scope.launch {
            step = when (withContext(Dispatchers.IO) { sender.sendTyped(digits, payload) }) {
                SendOutcome.Sent -> Tx.Sent
                SendOutcome.Unconfirmed -> Tx.NotFound("ui-tx-unconfirmed")
                SendOutcome.WrongCode -> Tx.NotFound("ui-tx-not-found")
                SendOutcome.Unreachable -> Tx.NotFound("ui-tx-failed")
                SendOutcome.NoDevice -> Tx.NotFound("ui-tx-none")
            }
            sending = false
        }
    }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (tooLong && (step == Tx.Pick || step is Tx.NotFound || step is Tx.Confirm))
            FText(s.t("ui-tx-too-long"), 13.sp, FontWeight.SemiBold, color = c.err, lineHeight = 18.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        when (val st = step) {
            Tx.Pick, Tx.NotCode, is Tx.NotFound -> {
                if (text == null) {
                    FText(s.t("ui-tx-what"), 12.sp, FontWeight.SemiBold, color = c.fg2)
                    BasicTextField(
                        what, { what = it },
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).background(c.field)
                            .border(1.dp, c.fieldBorder, RoundedCornerShape(12.dp)).padding(12.dp).semantics { contentDescription = s.t("ui-tx-what") },
                        textStyle = TextStyle(color = c.fg, fontSize = 12.sp, fontFamily = Fonts.mono, lineHeight = 18.sp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        cursorBrush = SolidColor(c.fg),
                        decorationBox = { inner -> Box { if (what.isEmpty()) FText(s.t("ui-tx-what-ph"), 12.sp, color = c.muted, mono = true); inner() } },
                    )
                }
                FText(s.t("ui-tx-how"), 13.sp, color = c.fg2, lineHeight = 19.sp)
                if (st == Tx.NotCode) FText(s.t("ui-tx-not-code"), 13.sp, FontWeight.SemiBold, color = c.err, lineHeight = 18.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                // kept while a typed code sends, so the camera doesn't stop and restart around it
                else QrScanner(onText = { q -> step = shareScanned(q)?.let { Tx.Confirm(it) } ?: Tx.NotCode }, active = !sending)
                CodeCard(code, { code = it; if (step is Tx.NotFound) step = Tx.Pick }, found, st, sending, ready = shareCode(code) != null && payload.isNotEmpty() && !tooLong, onGo = ::sendTyped)
                FText(s.t("ui-tx-sealed"), 12.sp, color = c.muted, lineHeight = 17.sp)
            }
            is Tx.Confirm -> {
                FText(if (name.isBlank()) s.t("ui-tx-ask-any") else s.t("ui-tx-ask", "name" to name), 17.sp, FontWeight.SemiBold, modifier = Modifier.padding(top = 24.dp))
                if (text == null) {
                    FText(s.t("ui-tx-what"), 12.sp, FontWeight.SemiBold, color = c.fg2)
                    BasicTextField(
                        what, { what = it },
                        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).background(c.field)
                            .border(1.dp, c.fieldBorder, RoundedCornerShape(12.dp)).padding(12.dp).semantics { contentDescription = s.t("ui-tx-what") },
                        textStyle = TextStyle(color = c.fg, fontSize = 12.sp, fontFamily = Fonts.mono, lineHeight = 18.sp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        cursorBrush = SolidColor(c.fg),
                        decorationBox = { inner -> Box { if (what.isEmpty()) FText(s.t("ui-tx-what-ph"), 12.sp, color = c.muted, mono = true); inner() } },
                    )
                }
                FText(s.t("ui-tx-sealed"), 13.sp, color = c.muted, lineHeight = 18.sp)
            }
            Tx.Sent -> Column(Modifier.fillMaxWidth().padding(top = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(FoxyColors.ConnectedBorder), contentAlignment = Alignment.Center) { FIcon(Icon.Check, Color.Black, 26.dp) }
                FText(s.t("ui-tx-sent"), 17.sp, FontWeight.SemiBold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                FText(s.t("ui-tx-sent-hint"), 13.sp, color = c.muted)
            }
            is Tx.Failed -> Column(Modifier.fillMaxWidth().padding(top = 24.dp).clip(RoundedCornerShape(12.dp)).background(c.errSoft).padding(14.dp)) {
                FText(s.t(if (st.unconfirmed) "ui-tx-unconfirmed" else "ui-tx-failed"), 14.sp, FontWeight.SemiBold, color = c.err, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (!st.unconfirmed) FText(s.t("ui-tx-failed-hint"), 12.sp, color = c.fg2, lineHeight = 17.sp)
            }
        }
    }
    val st = step
    val bar: Pair<Pair<String, () -> Unit>, Pair<String, () -> Unit>>? = when (st) {
        Tx.NotCode -> (s.t("ui-cancel") to onDone) to (s.t("ui-tx-scan-again") to { step = Tx.Pick })
        is Tx.Confirm -> (s.t("ui-cancel") to { step = Tx.Pick }) to (s.t("ui-tx-send") to { if (payload.isNotEmpty() && !tooLong) sendTo(st.to) })
        is Tx.Failed -> (s.t("ui-cancel") to onDone) to (s.t("ui-retry") to { sendTo(st.to) })
        Tx.Sent -> (s.t("ui-tx-title") to { code = ""; step = Tx.Pick }) to (s.t("ui-tx-done") to onDone)
        else -> null
    }
    if (bar != null) ActionBar {
        BarButton(bar.first.first, primary = false, enabled = !sending, modifier = Modifier.weight(1f), onClick = bar.first.second)
        BarButton(if (sending) s.t("ui-tx-sending") else bar.second.first, primary = true, enabled = !sending, modifier = Modifier.weight(1f), onClick = bar.second.second)
    }
}

/** "Or type the code from the other device": 8 digits, a send arrow, and what the search found. */
@Composable
private fun CodeCard(code: String, onCode: (String) -> Unit, found: Int?, st: Tx, sending: Boolean, ready: Boolean, onGo: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val label = s.t("ui-tx-code-or")
    val digits = code.count { it.isDigit() }.coerceAtMost(8)
    val notFound = st is Tx.NotFound && !sending
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.field).border(1.dp, c.fieldBorder, RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FText(label, 12.sp, FontWeight.SemiBold, color = c.muted, modifier = Modifier.weight(1f))
            FText("$digits/8", 12.sp, color = c.muted, mono = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                code, { v -> if (v.length <= 12) onCode(v.map { ch -> if (ch in '۰'..'۹') '0' + (ch - '۰') else if (ch in '٠'..'٩') '0' + (ch - '٠') else ch }.joinToString("")) },
                Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(c.bg)
                    .border(1.dp, if (notFound) c.err else c.fieldBorder, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 10.dp)
                    .semantics { contentDescription = label },
                textStyle = TextStyle(color = c.fg, fontSize = 22.sp, fontFamily = Fonts.mono),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (ready) onGo() }),
                cursorBrush = SolidColor(c.fg),
                decorationBox = { inner -> Box { if (code.isEmpty()) FText(s.t("ui-tx-code-ph"), 22.sp, color = c.muted, mono = true); inner() } },
            )
            val go = s.t("ui-tx-send")
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(if (ready) c.fg else c.field)
                .clickable(enabled = ready && !sending, onClick = onGo)
                .semantics { role = Role.Button; contentDescription = go; if (!ready || sending) disabled() }, contentAlignment = Alignment.Center) {
                FIcon(if (s.rtl) Icon.ChevronLeft else Icon.ChevronRight, if (ready) c.bg else c.muted, 20.dp)
            }
        }
        val (status, dot) = when {
            sending -> s.t("ui-tx-sending") to c.muted
            st is Tx.NotFound -> s.t(st.why) to c.err
            found == null -> s.t("ui-tx-searching") to c.muted
            found == 0 -> s.t("ui-tx-none") to c.muted
            else -> s.t("ui-tx-found", "count" to found.toString()) to FoxyColors.ConnectedBorder
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            FText(status, 12.sp, color = if (notFound) c.err else c.muted, lineHeight = 17.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
