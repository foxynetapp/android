package net.foxynet.foxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import net.foxynet.foxy.app.GeoFailure
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.flat
import net.foxynet.foxy.ui.theme.glass

/**
 * A provider geo file's first download failed: Retry, or the bundled files. Back closes it; core tries again later on
 * its own. (A failed update keeps the held files and says so in [GeoToastCard], no dialog.)
 */
@Composable
fun GeoUpdateFailed(f: GeoFailure, onRetry: () -> Unit, onDefault: () -> Unit, onDismiss: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val locale = android.icu.util.ULocale(if (s.locale == "fa") "fa@calendar=persian" else s.locale)
    val date = f.since?.let { android.icu.text.DateFormat.getInstanceForSkeleton("dMMM", locale).format(java.util.Date(it * 1000)) }
    // never downloaded: nothing to keep
    val title = s.t(if (date == null) "ui-geo-first-title" else "ui-geo-update-title")
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(22.dp))
                .background(c.bg.copy(alpha = 0.9f), RoundedCornerShape(22.dp)).padding(20.dp).semantics { paneTitle = title },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FText(title, 18.sp, FontWeight.SemiBold, lineHeight = 23.sp)
            val body = if (date == null) s.t("ui-geo-first-body", "provider" to f.provider, "file" to f.file, "why" to f.why)
                else s.t("ui-geo-update-body", "provider" to f.provider, "file" to f.file, "why" to f.why, "date" to date)
            FText(body, 13.sp, color = c.fg2, lineHeight = 19.sp)
            BarButton(s.t("ui-geo-retry"), primary = true, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), onClick = onRetry)
            Choice(s.t("ui-geo-default"), s.t("ui-geo-default-hint"), onDefault)
        }
    }
}

/**
 * The routing-file update toast, at the bottom over the main screen: "Updating routing files…" with its percent and
 * bar, then "Processing… 2/3", or the failure line (the previous files stay in use). It is a status, not a dialog.
 */
@Composable
fun GeoToastCard(t: net.foxynet.foxy.app.GeoToast, s: Strings) {
    val c = Foxy.colors
    val failed = t is net.foxynet.foxy.app.GeoToast.Failed
    val (text, pct, fraction) = when (t) {
        is net.foxynet.foxy.app.GeoToast.Updating -> Triple(s.t("ui-geo-updating"), if (t.percent >= 0) s.num("${t.percent}") + "%" else "", t.percent.coerceAtLeast(0) / 100f)
        is net.foxynet.foxy.app.GeoToast.Processing -> Triple(s.t("ui-geo-processing"), if (t.total > 0) s.num("${t.done}/${t.total}") else "", if (t.total > 0) t.done.toFloat() / t.total else 0f)
        net.foxynet.foxy.app.GeoToast.Failed -> Triple(s.t("ui-geo-update-failed"), "", 0f)
    }
    Box(Modifier.fillMaxSize().navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 16.dp), contentAlignment = Alignment.BottomCenter) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp)
                .semantics(mergeDescendants = true) { liveRegion = if (failed) LiveRegionMode.Assertive else LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (failed) FIcon(Icon.Warn, c.warn, 16.dp)
                FText(text, 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                if (pct.isNotEmpty()) FText(pct, 12.sp, color = c.fg2, tabular = true)
            }
            if (!failed) Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.raised)) {
                Box(Modifier.fillMaxWidth(fraction).height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.fg))
            }
        }
    }
}

/** One flat choice on a dialog's glass card: label, and a line under it. */
@Composable
internal fun Choice(label: String, sub: String, onClick: () -> Unit) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).flat(c, shape).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        FText(label, 15.sp, FontWeight.SemiBold)
        FText(sub, 12.sp, color = c.muted, lineHeight = 17.sp)
    }
}
