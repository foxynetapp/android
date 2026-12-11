package net.foxynet.foxy.ui

import net.foxynet.foxy.logged
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.foxynet.foxy.R
import net.foxynet.foxy.app.Server
import net.foxynet.foxy.app.json
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.flat
import uniffi.foxy.FoxyCore
import uniffi.foxy.maskSecrets
import uniffi.foxy.qrParts

/** A QR matrix (error correction H, so the centred logo can cover part of it); null when it doesn't fit. */
internal fun qr(text: String): BitMatrix? = runCatching {
    QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.H, EncodeHintType.MARGIN to 2))
}.getOrNull()

@Composable
fun QrCode(matrix: BitMatrix, size: androidx.compose.ui.unit.Dp, label: String, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(RoundedCornerShape(14.dp)).background(Color.White).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val n = matrix.width
            val cell = this.size.width / n
            for (y in 0 until n) for (x in 0 until n) if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
        // the Foxy logo on a white tile in the centre
        Box(Modifier.size(size * 0.2f).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(4.dp)) {
            Image(painterResource(R.drawable.logo), null, Modifier.fillMaxSize())
        }
    }
}

private fun copy(ctx: Context, text: String, secret: Boolean) {
    val clip = ClipData.newPlainText("Foxy", text)
    // Android 13+: keep secrets out of the clipboard preview
    if (secret) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
}

private fun osShare(ctx: Context, text: String, title: String) {
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title))
}

/** The Share sheet for one server: QR, the system share sheet, links, files, Copy as, details. */
@Composable
fun ShareSheet(core: FoxyCore, server: Server, onClose: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val ctx = LocalContext.current
    var opts by remember { mutableStateOf<JsonObject?>(null) }
    var revealed by remember { mutableStateOf(false) }
    var copyAs by remember { mutableStateOf(false) }
    var full by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var pendingSave by remember { mutableStateOf<String?>(null) }
    var sendTo by remember { mutableStateOf(false) }
    LaunchedEffect(server.id) { opts = withContext(Dispatchers.IO) { runCatching { json.parseToJsonElement(core.shareOptions(server.id)).jsonObject }.getOrNull() } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val text = pendingSave
        if (uri != null && text != null) {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
            note = s.t("ui-sh-saved")
        }
        pendingSave = null
    }
    val o = opts
    val secrets = o?.get("secrets")?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    fun shown(t: String) = if (revealed) t else maskSecrets(t, secrets)
    SheetFrame(if (sendTo) s.t("ui-tx-title") else if (copyAs) s.t("ui-sh-copy-as") else s.t("ui-share-server", "name" to server.name), onClose, fixedHeight = 740.dp,
        back = if (sendTo) ({ sendTo = false }) else if (copyAs) ({ copyAs = false }) else null) {
        if (o == null) return@SheetFrame
        // Foxy's own link: every setting, read by the other Foxy's Paste preview
        if (sendTo) { SendToDevice(o["foxy"]!!.jsonPrimitive.content, server.name, onDone = { sendTo = false }); return@SheetFrame }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            note?.let { FText(it, 12.sp, FontWeight.SemiBold, color = c.ok, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            if (copyAs) CopyAs(o, ::shown, revealed, { revealed = !revealed }) { t -> copy(ctx, t, true); note = s.t("ui-sh-copied") }
            else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Flag(server.country.orEmpty(), s, 28.dp)
                    Column(Modifier.weight(1f)) {
                        FText(server.name, 15.sp, FontWeight.SemiBold, maxLines = 1)
                        FText(protocolLabel(s, server.protocol), 12.sp, color = c.muted)
                    }
                }
                // one QR when it fits, else Foxy's multi-part codes, else a note
                val payload = o["qr"]!!.jsonPrimitive.content
                val single = remember(payload) { qr(payload) }
                val parts = remember(payload) { if (single == null) qrParts(payload) else emptyList() }
                var part by remember { mutableIntStateOf(0) }
                val m = single ?: parts.getOrNull(part)?.let { qr(it) }
                if (m != null) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val label = if (parts.isEmpty()) server.name else "${server.name} · ${s.num((part + 1).toString())}/${s.num(parts.size.toString())}"
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (parts.isNotEmpty()) RoundButton(if (s.rtl) Icon.ChevronRight else Icon.ChevronLeft, s.t("ui-sh-prev"), 48.dp, enabled = part > 0) { part-- }
                        QrCode(m, 220.dp, s.t("ui-sh-open-full", "what" to label), Modifier.clickable(role = Role.Button) { full = true })
                        if (parts.isNotEmpty()) RoundButton(if (s.rtl) Icon.ChevronLeft else Icon.ChevronRight, s.t("ui-sh-next"), 48.dp, enabled = part < parts.lastIndex) { part++ }
                    }
                    FText(label, 12.sp, color = c.muted)
                    if (o["qr_is_foxy"]?.jsonPrimitive?.content == "true") FText(s.t("ui-sh-foxy-only"), 11.sp, color = c.muted)
                    if (full) Dialog({ full = false }, DialogProperties(usePlatformDefaultWidth = false)) {
                        Box(Modifier.fillMaxSize().background(Color.White).clickable { full = false }, contentAlignment = Alignment.Center) {
                            QrCode(m, 340.dp, s.t("ui-sh-close-full"))
                        }
                    }
                } else FText(s.t("ui-sh-too-big"), 12.sp, color = c.muted)
                BarButton(s.t("ui-sh-os"), primary = true, modifier = Modifier.fillMaxWidth()) { osShare(ctx, payload, server.name) }
                DrillRow(s.t("ui-tx-title"), s.t("ui-tx-row-desc")) { sendTo = true }
                val exports = o["exports"]!!.jsonArray.map { it.jsonObject }
                exports.firstOrNull()?.let { e ->
                    val text = e["text"]!!.jsonPrimitive.content
                    val file = e["file_name"]?.jsonPrimitive?.content?.takeIf { it != "null" }
                    ShareRow(Icon.Link, if (file == null) s.t("ui-sh-link") else s.t("ui-sh-conf-label", "proto" to protocolLabel(s, server.protocol)),
                        if (file == null) s.t("ui-sh-link-desc", "scheme" to text.substringBefore("://")) else file,
                        shown(text), revealed, { revealed = !revealed }) {
                        Pill(s.t(if (file == null) "ui-sh-copy-link" else "ui-sh-copy"), c.flat, c.fg, c.fieldBorder) { copy(ctx, text, true); note = s.t("ui-sh-copied") }
                        if (file != null) Pill(s.t("ui-sh-save"), c.flat, c.fg, c.fieldBorder) { pendingSave = text; save.launch(file) }
                    }
                }
                val foxy = o["foxy"]!!.jsonPrimitive.content
                ShareRow(Icon.Share, s.t("ui-sh-foxy"), s.t("ui-sh-foxy-desc"), null, revealed, null) {
                    Pill(s.t("ui-sh-copy"), c.flat, c.fg, c.fieldBorder) { copy(ctx, foxy, true); note = s.t("ui-sh-copied") }
                }
                for (p in o["profiles"]!!.jsonArray.map { it.jsonObject }) {
                    val file = p["file_name"]?.jsonPrimitive?.content ?: "profile"
                    val text = p["text"]!!.jsonPrimitive.content
                    ShareRow(Icon.File, if (file.endsWith(".sswan")) s.t("ui-sh-sswan") else s.t("ui-sh-apple"), file, null, revealed, null) {
                        Pill(s.t("ui-sh-save"), c.flat, c.fg, c.fieldBorder) { pendingSave = text; save.launch(file) }
                    }
                }
                o["amnezia_key"]?.jsonPrimitive?.content?.takeIf { it != "null" }?.let { key ->
                    ShareRow(Icon.Key, s.t("ui-sh-amnezia"), s.t("ui-sh-amnezia-desc"), shown(key), revealed, { revealed = !revealed }) {
                        Pill(s.t("ui-sh-copy"), c.flat, c.fg, c.fieldBorder) { copy(ctx, key, true); note = s.t("ui-sh-copied") }
                    }
                }
                if ((o["copy_as"] as? JsonArray).orEmpty().isNotEmpty()) DrillRow(s.t("ui-sh-copy-as-row")) { copyAs = true }
                val details = o["details"]!!.jsonArray.map { it.jsonObject }
                if (details.isNotEmpty()) Column(Modifier.fillMaxWidth().flat(c, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { FText(s.t("ui-sh-details"), 14.sp, FontWeight.SemiBold); FText(s.t("ui-sh-details-desc"), 12.sp, color = c.muted) }
                        RoundButton(if (revealed) Icon.EyeOff else Icon.Eye, s.t(if (revealed) "ui-sh-hide" else "ui-sh-show"), 48.dp, tint = c.muted, iconSize = 17.dp) { revealed = !revealed }
                    }
                    for (d in details) Row(Modifier.semantics(mergeDescendants = true) { }) {
                        FText(s.t(d["label"]!!.jsonPrimitive.content), 12.sp, color = c.muted, modifier = Modifier.weight(1f))
                        val v = d["value"]!!.jsonPrimitive.content
                        FText(if (d["secret"]?.jsonPrimitive?.content == "true" && !revealed) "••••••" else v, 12.sp, mono = true)
                    }
                    Pill(s.t("ui-sh-copy-all"), c.flat, c.fg, c.fieldBorder) {
                        copy(ctx, details.joinToString("\n") { "${s.t(it["label"]!!.jsonPrimitive.content)}: ${it["value"]!!.jsonPrimitive.content}" }, true)
                        note = s.t("ui-sh-copied")
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareRow(icon: Icon, title: String, desc: String, preview: String?, revealed: Boolean, onReveal: (() -> Unit)?, actions: @Composable () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Column(Modifier.fillMaxWidth().flat(c, RoundedCornerShape(14.dp)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FIcon(icon, c.fg, 18.dp)
            Column(Modifier.weight(1f)) { FText(title, 14.sp, FontWeight.SemiBold); FText(desc, 12.sp, color = c.muted, maxLines = 1) }
            if (onReveal != null) RoundButton(if (revealed) Icon.EyeOff else Icon.Eye, s.t(if (revealed) "ui-sh-hide" else "ui-sh-show"), 48.dp, tint = c.muted, iconSize = 17.dp, onClick = onReveal)
        }
        if (preview != null) FText(preview, 11.sp, color = c.fg2, mono = true, maxLines = 3,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.field).padding(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    }
}

@Composable
private fun CopyAs(o: JsonObject, shown: (String) -> String, revealed: Boolean, onReveal: () -> Unit, onCopy: (String) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val formats = o["copy_as"]!!.jsonArray.map { it.jsonObject }
    var pick by remember { mutableIntStateOf(0) }
    val f = formats.getOrNull(pick) ?: return
    val key = f["format"]!!.jsonPrimitive.content
    Segmented(formats.mapIndexed { i, it ->
        i.toString() to s.t(when (it["format"]!!.jsonPrimitive.content) { "Clash" -> "ui-sh-fmt-clash"; "SingBox" -> "ui-sh-fmt-singbox"; else -> "ui-sh-fmt-xray" })
    }, pick.toString()) { pick = it.toInt() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FText(s.t(if (key == "Clash") "ui-sh-hint-clash" else "ui-sh-hint-outbound"), 12.sp, color = c.muted, modifier = Modifier.weight(1f))
        RoundButton(if (revealed) Icon.EyeOff else Icon.Eye, s.t(if (revealed) "ui-sh-hide" else "ui-sh-show"), 48.dp, tint = c.muted, iconSize = 17.dp, onClick = onReveal)
    }
    val text = f["text"]!!.jsonPrimitive.content
    FText(shown(text), 11.sp, color = c.fg2, mono = true,
        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp).clip(RoundedCornerShape(10.dp)).background(c.field).horizontalScroll(rememberScrollState()).padding(10.dp))
    BarButton(s.t("ui-sh-copy"), primary = true, modifier = Modifier.fillMaxWidth()) { onCopy(text) }
}

/** A link with everything after the scheme hidden (until "Show secrets"): it carries credentials or a token. */
private fun masked(link: String) = link.substringBefore("://", "") .let { if (it.isEmpty()) "••••••••" else "$it://••••••••" }

/**
 * Share for a group (share.md): a subscription shares its URL (QR, masked URL, Copy, the plan warning); a user
 * group shares its servers as one link per line (one QR per server with previous / next, Copy list, Save .txt).
 */
@Composable
fun GroupShareSheet(core: FoxyCore, group: net.foxynet.foxy.app.Group, count: Int, onClose: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val ctx = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var revealed by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var idx by remember { mutableIntStateOf(0) }
    var full by remember { mutableStateOf(false) }
    var sendTo by remember { mutableStateOf(false) }
    LaunchedEffect(group.id) {
        withContext(Dispatchers.IO) { runCatching { core.shareGroup(group.id) }.logged("share", "group ${group.id}") }.onSuccess { text = it }.onFailure { failed = it.message ?: "" }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val t = text
        if (uri != null && t != null) { ctx.contentResolver.openOutputStream(uri)?.use { it.write(t.toByteArray()) }; note = s.t("ui-sh-saved") }
    }
    val sub = group.subscription
    SheetFrame(if (sendTo) s.t("ui-tx-title") else s.t("ui-share-server", "name" to group.name), onClose, fixedHeight = 740.dp,
        back = if (sendTo) ({ sendTo = false }) else null) {
        failed?.let { FText(it, 13.sp, color = c.err, modifier = Modifier.padding(horizontal = 20.dp)); return@SheetFrame }
        val t = text ?: return@SheetFrame
        if (sendTo) { SendToDevice(t, group.name, onDone = { sendTo = false }); return@SheetFrame }
        val lines = if (sub) listOf(t) else t.lines().filter { it.isNotBlank() }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            note?.let { FText(it, 12.sp, FontWeight.SemiBold, color = c.ok, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            Column {
                FText(group.name, 15.sp, FontWeight.SemiBold, maxLines = 1)
                FText(s.num(s.t(if (sub) "ui-sh-sub-meta" else "ui-sh-group-meta", "n" to count.toString())), 12.sp, color = c.muted)
            }
            val cur = lines.getOrNull(idx.coerceIn(0, (lines.size - 1).coerceAtLeast(0)))
            val m = remember(cur) { cur?.let { qr(it) } }
            if (m != null) Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val label = if (lines.size > 1) "${s.num((idx + 1).toString())}/${s.num(lines.size.toString())}" else group.name
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (lines.size > 1) RoundButton(if (s.rtl) Icon.ChevronRight else Icon.ChevronLeft, s.t("ui-sh-prev"), 48.dp, enabled = idx > 0) { idx-- }
                    QrCode(m, 220.dp, s.t("ui-sh-open-full", "what" to label), Modifier.clickable(role = Role.Button) { full = true })
                    if (lines.size > 1) RoundButton(if (s.rtl) Icon.ChevronLeft else Icon.ChevronRight, s.t("ui-sh-next"), 48.dp, enabled = idx < lines.lastIndex) { idx++ }
                }
                if (lines.size > 1) FText(label, 12.sp, color = c.muted)
                if (full) Dialog({ full = false }, DialogProperties(usePlatformDefaultWidth = false)) {
                    Box(Modifier.fillMaxSize().background(Color.White).clickable { full = false }, contentAlignment = Alignment.Center) { QrCode(m, 340.dp, s.t("ui-sh-close-full")) }
                }
            } else if (cur != null) FText(s.t("ui-sh-too-big"), 12.sp, color = c.muted)
            BarButton(s.t(if (sub) "ui-sh-os-url" else "ui-sh-os-list"), primary = true, modifier = Modifier.fillMaxWidth()) { osShare(ctx, t, group.name) }
            DrillRow(s.t("ui-tx-title"), s.t("ui-tx-row-desc")) { sendTo = true }
            if (sub) {
                ShareRow(Icon.Link, s.t("ui-sh-sub-url"), s.t("ui-sh-sub-url-desc"), if (revealed) t else masked(t), revealed, { revealed = !revealed }) {
                    Pill(s.t("ui-sh-copy-url"), c.flat, c.fg, c.fieldBorder) { copy(ctx, t, true); note = s.t("ui-sh-copied") }
                }
                FText(s.t("ui-sh-sub-warn", "name" to group.name), 12.sp, color = c.muted)
            } else {
                ShareRow(Icon.Link, s.t("ui-sh-all", "n" to lines.size.toString()), s.t("ui-sh-list-desc"),
                    if (revealed) t else lines.joinToString("\n", transform = ::masked), revealed, { revealed = !revealed }) {
                    Pill(s.t("ui-sh-copy-list"), c.flat, c.fg, c.fieldBorder) { copy(ctx, t, true); note = s.t("ui-sh-copied") }
                    Pill(s.t("ui-sh-save-txt"), c.flat, c.fg, c.fieldBorder) { save.launch("${group.name}.txt") }
                }
                FText(s.t("ui-sh-group-note"), 12.sp, color = c.muted)
            }
        }
    }
}
