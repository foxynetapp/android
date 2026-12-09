package net.foxynet.foxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.flat
import net.foxynet.foxy.ui.theme.glass

/**
 * The one-time L3 routing question: two flat choices on one glass card; closing it (back,
 * scrim) means IP rules only. [onPick] gets true for All rules.
 */
@Composable
fun L3Question(onPick: (Boolean) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Dialog(onDismissRequest = { onPick(false) }) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(22.dp))
                .background(c.bg.copy(alpha = 0.9f), RoundedCornerShape(22.dp)).padding(20.dp).semantics { paneTitle = s.t("l3q-title") },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FText(s.t("l3q-title"), 18.sp, FontWeight.SemiBold, lineHeight = 23.sp)
            FText(s.t("l3q-body"), 13.sp, color = c.fg2, lineHeight = 19.sp, modifier = Modifier.padding(bottom = 4.dp))
            Choice(s.t("l3q-all"), s.t("l3q-all-sub")) { onPick(true) }
            Choice(s.t("l3q-ip"), s.t("l3q-ip-sub")) { onPick(false) }
            FText(s.t("l3q-foot"), 12.sp, color = c.muted, lineHeight = 17.sp, modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp))
        }
    }
}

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

/** "Rules on these tunnels: IP rules only." with Change (opens Settings); gone after 6 s. */
@Composable
fun L3SavedToast(value: String, onChange: () -> Unit, onTimeout: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    LaunchedEffect(value) { delay(6_000); onTimeout() }
    val choice = s.t(if (value == "AllRules") "ui-set-l3-all" else "ui-set-l3-ip")
    Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(16.dp))
                .background(c.bg.copy(alpha = 0.9f), RoundedCornerShape(16.dp)).padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FText(s.t("l3q-saved", "choice" to choice), 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
            BarButton(s.t("l3q-change"), primary = false, onClick = onChange)
        }
    }
}
