package net.foxynet.foxy.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.foxynet.foxy.ui.theme.Foxy

private class Notice(val key: String, val title: String, val licence: String, val body: String)

/** Parses `assets/notices.txt` (tools/gen_notices.py). */
private fun parse(text: String): List<Notice> {
    val shared = HashMap<String, String>()
    val entries = mutableListOf<Triple<List<String>, MutableList<String>, Boolean>>()
    for (line in text.lines()) {
        if (line.startsWith("§ ")) {
            val head = line.removePrefix("§ ")
            if (head.startsWith("#")) entries += Triple(listOf(head.removePrefix("#")), mutableListOf(), true)
            else entries += Triple(head.split('\t'), mutableListOf(), false)
        } else entries.lastOrNull()?.second?.add(line)
    }
    for ((h, b, isText) in entries) if (isText) shared[h[0]] = b.joinToString("\n").trim()
    return entries.filter { !it.third }.map { (h, b, _) ->
        val body = b.joinToString("\n") { l ->
            when {
                l.startsWith("§= ") -> shared[l.removePrefix("§= ")].orEmpty()
                l.startsWith("§- ") -> "— " + l.removePrefix("§- ")
                else -> l
            }
        }.trim()
        Notice(h[0], h.getOrElse(1) { h[0] }, h.getOrElse(2) { "" }, body)
    }
}

/** Third-party notices (offline, filterable): every component under its own licence, the app under GPLv3. */
@Composable
fun NoticesSheet(onClose: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val ctx = LocalContext.current
    val all = remember { runCatching { parse(ctx.assets.open("notices.txt").use { it.readBytes().decodeToString() }) }.getOrDefault(emptyList()) }
    var query by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<Notice?>(null) }
    val o = open
    SheetFrame(o?.title ?: s.t("ui-set-notices"), onClose, fixedHeight = 740.dp, back = if (o != null) ({ open = null }) else null) {
        if (o != null) {
            // licence texts are English and left to right
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                LazyColumn(Modifier.weight(1f).padding(horizontal = 20.dp)) {
                    item { FText(o.licence, 12.sp, FontWeight.SemiBold, color = c.fg2, modifier = Modifier.padding(bottom = 8.dp)) }
                    items(o.body.split("\n\n")) { FText(it, 11.sp, color = c.fg2, mono = true, lineHeight = 15.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                }
            }
            return@SheetFrame
        }
        Column(Modifier.padding(horizontal = 20.dp)) {
            FText(s.t("ui-nt-intro"), 12.sp, color = c.muted, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 8.dp))
            TextBox(query, s.t("ui-nt-filter"), placeholder = s.t("ui-nt-filter")) { query = it }
        }
        val shown = all.filter { query.isBlank() || it.title.contains(query, true) || it.licence.contains(query, true) }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            if (shown.isEmpty()) item { FText(s.t("ui-nt-none"), 13.sp, color = c.muted, modifier = Modifier.padding(8.dp)) }
            items(shown, key = { it.key }) { n ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button) { open = n }.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FText(n.title, 13.sp, FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f))
                    FText(n.licence, 11.sp, color = c.muted, maxLines = 1)
                }
            }
        }
    }
}
