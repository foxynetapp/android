package net.foxynet.foxy.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import net.foxynet.foxy.ui.theme.outerGlow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.foxynet.foxy.app.Announcement
import net.foxynet.foxy.app.LoginUi
import net.foxynet.foxy.app.Server
import net.foxynet.foxy.app.Usub
import net.foxynet.foxy.app.UsubView
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.flat
import net.foxynet.foxy.ui.theme.glass

/** What the subscription notices and the account card can do (the store's commands). */
interface UsubActions {
    fun loginAgain(group: Long)
    fun acceptKey(group: Long)
    fun undoMove(group: Long)
    fun dismiss(group: Long, id: String)
    fun open(url: String)
    /** "Update now" (a subscription the provider's answers stopped). */
    fun refresh(group: Long)
}

/**
 * Opens an https page in a Custom Tab (the extra makes Chrome and other browsers show one; no library needed),
 * else the default browser.
 */
fun openBrowser(ctx: Context, url: String) {
    val https = Usub.safeLink(url) ?: return
    val i = Intent(Intent.ACTION_VIEW, Uri.parse(https)).putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
    runCatching { ctx.startActivity(i) }
}

/** A host or key shown as-is: monospace and left to right (a lookalike stays visible as `xn--`). */
@Composable
private fun Ltr(text: String, size: Int = 13, color: Color = Foxy.colors.fg, weight: FontWeight = FontWeight.Normal) =
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { FText(text, size.sp, weight, color = color, mono = true) }

/** A translated label (in the UI's direction) and a fingerprint (always left to right). */
@Composable
private fun Labelled(label: String, fp: String) {
    val c = Foxy.colors
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FText(label.trim().trimEnd(':', '：').trim(), 11.sp, color = c.fg2)
        Ltr(fp, 11, c.fg)
    }
}

/** The Add sheet's login step: address, the host to confirm, the browser wait, then the servers. */
@Composable
fun ColumnScope.LoginStep(state: LoginUi, address: String, onAddress: (String) -> Unit, label: String, onLabel: (String) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    when (state) {
        LoginUi.Idle, LoginUi.Checking, is LoginUi.Failed -> {
            FText(s.t("usub-login-address"), 12.sp, FontWeight.SemiBold, color = c.fg2, modifier = Modifier.padding(bottom = 6.dp))
            TextBox(address, s.t("usub-login-address"), mono = true, placeholder = s.t("usub-login-address-ph"), onText = onAddress)
            FText(s.t("usub-login-address-hint"), 12.sp, color = c.muted, lineHeight = 17.sp, modifier = Modifier.padding(top = 8.dp))
            val status = when (state) {
                LoginUi.Checking -> s.t("usub-login-checking") to c.muted
                is LoginUi.Failed -> s.t("usub-login-failed", "error" to s.t(state.message)) to c.err
                else -> null
            }
            status?.let { (t, col) -> FText(t, 12.sp, FontWeight.SemiBold, color = col, modifier = Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
        }
        is LoginUi.Confirm -> Column(Modifier.fillMaxWidth().flat(c, RoundedCornerShape(16.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FText(s.t("usub-login-confirm"), 12.sp, color = c.muted)
            val unicode = runCatching { java.net.IDN.toUnicode(state.host) }.getOrDefault(state.host)
            // the ASCII host is what the provider is; a lookalike's Unicode form is shown only beside it
            Ltr(state.host, 16, weight = FontWeight.SemiBold)
            if (unicode != state.host) FText(s.t("usub-login-ascii", "host" to unicode), 12.sp, color = c.warn)
            state.fingerprint?.let { Labelled(s.t("usub-login-key", "fp" to ""), it) }
            FText(s.t("usub-login-label"), 12.sp, FontWeight.SemiBold, color = c.fg2, modifier = Modifier.padding(top = 8.dp))
            TextBox(label, s.t("usub-login-label"), placeholder = s.t("usub-login-label-ph"), onText = onLabel)
        }
        LoginUi.Waiting, LoginUi.Finishing, is LoginUi.Done -> Column(
            Modifier.fillMaxWidth().flat(c, RoundedCornerShape(16.dp)).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FText(s.t(if (state == LoginUi.Waiting) "usub-login-waiting" else "usub-login-finishing"), 15.sp, FontWeight.SemiBold)
            if (state == LoginUi.Waiting) FText(s.t("usub-login-waiting-d"), 12.sp, color = c.muted, lineHeight = 17.sp)
        }
    }
}

/** A notice on a subscription: a soft tinted box with a title, text and up to two actions. */
@Composable
private fun Notice(tint: Color, soft: Color, title: String, body: String?, actions: List<Pair<String, () -> Unit>>, extra: @Composable () -> Unit = {}) {
    val c = Foxy.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(soft).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FText(title, 13.sp, FontWeight.SemiBold, color = tint)
        body?.let { FText(it, 12.sp, color = c.fg2, lineHeight = 17.sp) }
        extra()
        if (actions.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { for ((t, a) in actions) TextLink(t, onClick = a) }
    }
}

/** An announcement card; a critical one is also the main screen's banner. */
@Composable
fun AnnouncementCard(group: Long, a: Announcement, actions: UsubActions) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val (tint, soft) = when (a.level) { "Critical" -> c.err to c.errSoft; "Warning" -> c.warn to c.warnSoft; else -> c.fg to c.flat }
    // provider text, shown as plain text (never markup) and in the provider's own words
    Notice(tint, soft, a.title.ifEmpty { a.text }, a.text.takeIf { a.title.isNotEmpty() },
        a.buttons.map { (label, url) -> label to { actions.open(url) } } + (s.t("usub-dismiss") to { actions.dismiss(group, a.id) }))
}

/** The subscription's notices under its tab: logged out, provider key changed, moved, announcement, then usage. */
@Composable
fun SubscriptionNotices(group: Long, v: UsubView, actions: UsubActions, loginBusy: Boolean) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (v.loggedOut) Notice(c.warn, c.warnSoft, s.t("usub-logged-out"), s.t("usub-logged-out-d"),
            if (loginBusy) emptyList() else listOf(s.t("usub-login-again") to { actions.loginAgain(group) }))
        if (v.pending.isNotEmpty()) Notice(c.err, c.errSoft, s.t("usub-key-changed"), s.t("usub-key-changed-d"), listOf(s.t("usub-key-confirm") to { actions.acceptKey(group) })) {
            v.pinned.forEach { Labelled(s.t("usub-key-old", "fp" to ""), it) }
            v.pending.forEach { Labelled(s.t("usub-key-new", "fp" to ""), it) }
        }
        v.movedFrom?.let { Notice(c.fg, c.flat, s.t("usub-moved", "host" to v.host), null, listOf(s.t("usub-undo") to { actions.undoMove(group) })) }
        v.status?.let { st ->
            val action: List<Pair<String, () -> Unit>> = when {
                st.url != null -> listOf(s.t("usub-answer-open") + " · " + Usub.host(st.url) to { actions.open(st.url) })
                st.stopped -> listOf(s.t("usub-answer-update") to { actions.refresh(group) })
                else -> emptyList()
            }
            val (tint, soft) = if (st.answer == "maintenance") c.fg to c.flat else c.warn to c.warnSoft
            // the provider's own words (plain text, cut by core) after ours
            val body = listOfNotNull(s.t("usub-answer-${st.answer}-d"), st.title, st.detail).joinToString("\n")
            Notice(tint, soft, s.t("usub-answer-${st.answer}"), body, action)
        }
        v.announcement?.let { AnnouncementCard(group, it, actions) }
        Usage(v, s)
    }
}

/**
 * Plan and state on one line, the data left as a bar (green, amber past 70 % used, red past 90 %), and the
 * expiry as coloured text (no start date to draw a bar from).
 */
@Composable
private fun Usage(v: UsubView, s: Strings) {
    val c = Foxy.colors
    listOfNotNull(v.plan, v.state.takeIf { it != "Active" }?.let { s.t("usub-state-${it.lowercase()}") })
        .takeIf { it.isNotEmpty() }?.let { FText(it.joinToString(" · "), 12.sp, color = c.muted, maxLines = 1) }
    v.totalBytes?.takeIf { it > 0 }?.let { total ->
        val used = (v.usedBytes ?: 0).coerceIn(0, total)
        val f = used.toFloat() / total
        val tint = when { f >= 0.9f -> c.err; f >= 0.7f -> c.warn; else -> c.ok }
        fun gb(b: Long) = s.t("ui-gb", "n" to s.num("%.1f".format(b / 1e9)))
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth()) {
                FText(s.t("ui-sub-data-left") + " " + gb(total - used), 12.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                FText(gb(used) + " / " + gb(total), 11.sp, color = c.muted, tabular = true)
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(c.raised)) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(tint))
            }
        }
    }
    v.expire?.let { at ->
        val days = ((at - System.currentTimeMillis() / 1000) / 86_400).coerceAtLeast(0)
        val tint = when { days <= 3 -> c.err; days <= 7 -> c.warn; else -> c.ok }
        FText(s.t("ui-sub-expires") + " " + s.t("ui-days", "count" to s.num(days.toString())) + " · " + s.date(at), 12.sp, FontWeight.SemiBold, color = tint)
    }
}

/** The group editor's account card: plan, state, devices and the provider's links with their host. */
@Composable
fun AccountCard(v: UsubView, actions: UsubActions) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Column(Modifier.fillMaxWidth().flat(c, RoundedCornerShape(16.dp)).padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProviderLogo(if (c.dark) v.logoDark ?: v.logo else v.logo)
            Column(Modifier.weight(1f)) {
                FText(v.label ?: v.host, 14.sp, FontWeight.SemiBold, maxLines = 1)
                Ltr(v.host, 11, c.muted)
            }
            val (tint, key) = when (v.state) { "Active" -> c.ok to "usub-state-active"; "Limited", "Expired" -> c.warn to "usub-state-${v.state.lowercase()}"; else -> c.err to "usub-state-disabled" }
            FText(s.t(if (v.loggedOut) "usub-logged-out" else key), 12.sp, FontWeight.SemiBold, color = if (v.loggedOut) c.warn else tint)
        }
        v.stateMessage?.let { FText(it, 12.sp, color = c.fg2) }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            v.plan?.let { Field(s.t("usub-plan"), it) }
            v.devicesUsed?.let { used ->
                val total = v.devicesAllowed?.takeIf { it > 0 }?.let { s.num(it.toString()) } ?: "∞"
                Field(s.t("usub-devices"), s.t("usub-devices-n", "used" to s.num(used.toString()), "total" to total))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, url) in listOf("usub-renew" to v.renewUrl, "usub-panel" to v.panelUrl, "usub-support" to v.supportUrl)) {
                url ?: continue
                Column {
                    TextLink(s.t(key)) { actions.open(url) }
                    Ltr(Usub.host(url), 10, c.muted) // where the link goes, before it opens
                }
            }
        }
    }
}

@Composable
private fun Field(k: String, v: String) {
    val c = Foxy.colors
    Column { FText(k, 11.sp, color = c.muted); FText(v, 13.sp, FontWeight.SemiBold) }
}

/** The main screen's banner for a critical announcement (never modal; dismissed like the card). */
@Composable
fun CriticalBanner(group: Long, a: Announcement, actions: UsubActions, modifier: Modifier) {
    val c = Foxy.colors
    Box(modifier.fillMaxWidth().padding(horizontal = 12.dp).glass(c, LocalHaze.current, GlassLevel.Glass, RoundedCornerShape(16.dp))
        .semantics { liveRegion = LiveRegionMode.Polite }) {
        AnnouncementCard(group, a, actions)
    }
}

/** The second line of a provider row: protocol, members, city, ×N, the status message, tags; or why it can't connect. */
fun serverDetail(r: Server, s: Strings): String {
    val d = r.display
    if (r.inert) return s.t("usub-unusable", "reason" to (d.unusable ?: s.t("ui-not-built")))
    return listOfNotNull(
        protocolLabel(s, r.protocol).takeIf { r.protocol != "balancer" },
        Usub.members(r)?.let { s.t("usub-members", "n" to s.num(it.toString())) },
        d.city,
        d.multiplier?.takeIf { it != 1.0 }?.let { "×" + s.num(if (it % 1.0 == 0.0) it.toLong().toString() else it.toString()) },
        d.statusMessage?.takeIf { d.status != "Normal" },
        d.tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
    ).joinToString(" · ")
}

/**
 * A provider status after the server's name: ⭐ Recommended and ✨ New shine (a gradient, a light top edge, a soft glow;
 * white text at AA on every stop), 🛠️ Maintenance warns (the server may be down), ❌ Being retired steps back. The
 * emoji is decoration: screen readers hear the word.
 */
@Composable
internal fun StatusPill(status: String, s: Strings) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(50)
    val label = s.t("usub-status-${status.lowercase()}")
    val (emoji, look) = when (status) {
        "Recommended" -> "⭐" to Modifier.outerGlow(Color(0x7322C55E), 8.dp, 8.dp)
            .background(Brush.linearGradient(listOf(Color(0xFF047857), Color(0xFF15803D), Color(0xFF0F766E))), shape)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.Transparent)), shape)
        "New" -> "✨" to Modifier.outerGlow(Color(0x8C6366F1), 8.dp, 8.dp)
            .background(Brush.linearGradient(listOf(Color(0xFF4F46E5), Color(0xFF5B5BF0), Color(0xFF2563EB))), shape)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.45f), Color.Transparent)), shape)
        "Maintenance" -> "🛠️" to Modifier.background(c.warnSoft, shape).border(1.dp, c.warn.copy(alpha = 0.55f), shape)
        "Deprecated" -> "❌" to Modifier.border(1.dp, c.border, shape)
        else -> return
    }
    val fg = when (status) { "Maintenance" -> c.warn; "Deprecated" -> c.muted; else -> Color.White }
    Row(
        look.padding(horizontal = 6.dp).height(16.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        FText(emoji, 9.sp, modifier = Modifier.clearAndSetSemantics {})
        FText(label, 10.sp, FontWeight.SemiBold, color = fg, maxLines = 1)
    }
}

/**
 * Server load as a small half-circle gauge, no number on screen (USUB `load_percent`; read out as "Server load 73
 * percent"): the arc fills over the muted track, amber from 70 %, red from 90 %. One drawArc pair per row.
 */
@Composable
internal fun LoadGauge(percent: Int, s: Strings) {
    val c = Foxy.colors
    val p = percent.coerceIn(0, 100)
    val col = when { p >= 90 -> c.err; p >= 70 -> c.warn; else -> c.fg2 }
    Canvas(Modifier.size(16.dp, 10.dp).semantics { contentDescription = s.t("usub-load-a11y", "p" to s.num(p.toString())) }) {
        val w = 2.4.dp.toPx()
        val r = 5.5.dp.toPx()
        val topLeft = Offset(size.width / 2 - r, 8.5.dp.toPx() - r)
        val arc = Size(r * 2, r * 2)
        val stroke = Stroke(w, cap = StrokeCap.Round)
        drawArc(c.border, 180f, 180f, false, topLeft, arc, style = stroke)
        if (p > 0) drawArc(col, 180f, 180f * p / 100f, false, topLeft, arc, style = stroke)
    }
}

/** The provider's logo (USUB §4.9; checked by core) on a neutral tile; PNG and ICO decode here, an SVG shows nothing. */
@Composable
private fun ProviderLogo(bytes: ByteArray?) {
    val c = Foxy.colors
    val image = androidx.compose.runtime.remember(bytes) {
        bytes?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
    } ?: return
    Box(Modifier.padding(end = 12.dp).size(44.dp).flat(c, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Image(image, contentDescription = null, modifier = Modifier.size(36.dp))
    }
}
