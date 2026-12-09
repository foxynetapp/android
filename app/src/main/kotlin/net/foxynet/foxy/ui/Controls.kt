package net.foxynet.foxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.flat
import net.foxynet.foxy.ui.theme.glass

/** One of a set (radio semantics) or, with [multi], a toggle with a check mark; 48dp touch target. */
@Composable
fun Chip(text: String, on: Boolean, multi: Boolean = false, onClick: () -> Unit) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(18.dp)
    val sel = if (multi) Modifier.toggleable(on, role = Role.Checkbox) { onClick() } else Modifier.selectable(on, role = Role.RadioButton, onClick = onClick)
    Box(Modifier.heightIn(min = 48.dp).then(sel), contentAlignment = Alignment.Center) {
        Row(
            Modifier.heightIn(min = 36.dp).clip(shape)
                .then(if (on) Modifier.background(c.fg) else Modifier.flat(c, shape)).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (multi && on) FIcon(Icon.Check, c.bg, 13.dp)
            FText(text, 12.sp, FontWeight.Medium, color = if (on) c.bg else c.fg)
        }
    }
}

/** A segmented control (one of a few): one flat container, the picked segment raised. */
@Composable
fun Segmented(options: List<Pair<String, String>>, selected: String?, onPick: (String) -> Unit) {
    val c = Foxy.colors
    Row(
        Modifier.fillMaxWidth().flat(c, RoundedCornerShape(12.dp)).padding(4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((value, label) in options) {
            val on = value == selected
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp).clip(RoundedCornerShape(9.dp))
                    .then(if (on) Modifier.background(c.raised) else Modifier)
                    .selectable(on, role = Role.RadioButton) { onPick(value) }.padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) { FText(label, 12.sp, if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) c.fg else c.fg2, maxLines = 2, align = androidx.compose.ui.text.style.TextAlign.Center) }
        }
    }
}

/** An underlined text action (12/500, fg2): "Paste from clipboard", "Generate UUID", "Change". */
@Composable
fun TextLink(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = Foxy.colors
    Box(modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
        androidx.compose.material3.Text(
            text,
            style = androidx.compose.ui.text.TextStyle(
                fontFamily = fontFor(LocalStrings.current), fontSize = 12.sp, fontWeight = FontWeight.Medium,
                color = c.fg2, textDecoration = TextDecoration.Underline,
            ),
        )
    }
}

/** The sheet's bottom action bar: a top hairline, radius-14 buttons. */
@Composable
fun ActionBar(content: @Composable RowScope.() -> Unit) {
    val c = Foxy.colors
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.fieldBorder))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), content = content,
        )
    }
}

/** A bar button: primary = neutral solid (`--fg` on `--bg`, never orange); disabled at 0.4. */
@Composable
fun BarButton(text: String, primary: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier, clickLabel: String? = null, onClick: () -> Unit) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.heightIn(min = 48.dp).widthIn(min = 88.dp).alpha(if (enabled) 1f else 0.4f).clip(shape)
            .then(if (primary) Modifier.background(c.fg) else Modifier.flat(c, shape))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = clickLabel, onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { FText(text, 14.sp, FontWeight.SemiBold, color = if (primary) c.bg else c.fg) }
}

/** "Discard changes?" (ui-ed-discard-q): keep editing is the default. */
@Composable
fun DiscardDialog(name: String, onKeep: () -> Unit, onDiscard: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Dialog(onDismissRequest = onKeep) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(20.dp))
                .background(c.bg.copy(alpha = 0.9f), RoundedCornerShape(20.dp)).padding(20.dp).semantics { paneTitle = s.t("ui-ed-discard-q") },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FText(s.t("ui-ed-discard-q"), 17.sp, FontWeight.SemiBold)
            FText(s.t("ui-ed-discard-d", "name" to name), 13.sp, color = c.fg2, lineHeight = 19.sp)
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BarButton(s.t("ui-ed-discard"), primary = false, modifier = Modifier.weight(1f), onClick = onDiscard)
                BarButton(s.t("ui-ed-keep"), primary = true, modifier = Modifier.weight(1f), onClick = onKeep)
            }
        }
    }
}

/** Scrim-free full-size box helper for overlays. */
@Composable
fun Overlay(color: Color, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(color)) { content() }
}
