package net.foxynet.foxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.foxynet.foxy.app.AppState
import net.foxynet.foxy.app.Conn
import net.foxynet.foxy.app.Server
import net.foxynet.foxy.ui.theme.Foxy

/** One palette row: an action, a server, or "search settings for …". */
private class PalItem(val section: String, val label: String, val sub: String, val icon: Icon, val right: String? = null, val country: String? = null, val run: () -> Unit)

/**
 * The command palette (search button; "Type a command, server or setting"): actions, then every server,
 * then a jump into Settings' search. Running an item closes the palette (the main screen shows the result).
 * Limitation: no Ctrl+K and no in-place settings switches yet.
 */
@Composable
fun PaletteSheet(
    state: AppState, s: Strings, actions: MainActions, onClose: () -> Unit,
    onPick: (Server) -> Unit, onLatency: () -> Unit, onSettings: (String) -> Unit,
) {
    val c = Foxy.colors
    var q by remember { mutableStateOf("") }
    val live = state.session.conn is Conn.Connected || state.session.conn is Conn.Connecting
    val sel = state.selected
    fun close(then: () -> Unit) = { onClose(); then() }
    val all = buildList {
        val act = s.t("ui-pal-actions")
        add(PalItem(act, s.t(if (live) "ui-disconnect" else "ui-connect"),
            sel?.let { "${it.name} · ${protocolLabel(s, it.protocol)} · ${s.t(if (live) "ui-pal-connected" else "ui-pal-disconnected")}" } ?: s.t("ui-pal-no-server"),
            Icon.Power, run = close { if (sel == null) actions.openAdd(null) else actions.toggle() }))
        add(PalItem(act, s.t("ui-pal-add"), s.t("ui-pal-add-sub"), Icon.Plus, run = close { actions.openAdd(null) }))
        add(PalItem(act, s.t("ui-pal-latency"), s.t("ui-lat-tcp"), Icon.Signal, run = close(onLatency)))
        add(PalItem(act, s.t("ui-pal-logs"), s.t("ui-pal-logs-sub"), Icon.Terminal, run = close { actions.openLog() }))
        add(PalItem(act, s.t("ui-pal-settings"), s.t("ui-pal-settings-sub"), Icon.Cog, run = close { onSettings("") }))
        for (g in state.groups) for (sv in state.servers[g.id].orEmpty()) {
            val current = live && sv.id == sel?.id
            val ms = state.latency[sv.id]?.ms?.let { s.num(it.toString()) + " " + s.t("ui-unit-ms") }
            add(PalItem(s.t("ui-pal-servers"), sv.name,
                listOfNotNull(protocolLabel(s, sv.protocol), g.name, s.t("ui-pal-connected").takeIf { current }).joinToString(" · "),
                Icon.Pin, ms, sv.country.orEmpty(), run = close { if (!current) onPick(sv) }))
        }
    }
    val query = q.trim()
    val shown = if (query.isEmpty()) all else all.filter { it.label.contains(query, true) || it.sub.contains(query, true) } +
        PalItem(s.t("ui-pal-results"), s.t("ui-set-search"), "“$query”", Icon.Cog, run = close { onSettings(query) })
    SheetFrame(s.t("ui-kb-palette"), onClose, maxHeight = 2000.dp) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            TextBox(q, s.t("ui-pal-ph"), placeholder = s.t("ui-pal-ph")) { q = it }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).padding(horizontal = 10.dp).padding(bottom = 12.dp)) {
            var last: String? = null
            for (it in shown) {
                if (it.section != last) {
                    last = it.section
                    val title = it.section
                    item { FText(title.uppercase(), 11.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.6.sp, modifier = Modifier.padding(start = 10.dp, top = 14.dp, bottom = 4.dp).semantics { heading() }) }
                }
                item { Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = it.run).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (it.country != null) Flag(it.country, s, 22.dp) else FIcon(it.icon, c.fg2, 18.dp)
                    Column(Modifier.weight(1f)) {
                        FText(it.label, 14.sp, FontWeight.SemiBold, maxLines = 1)
                        FText(it.sub, 12.sp, color = c.muted, maxLines = 1)
                    }
                    it.right?.let { r -> FText(r, 12.sp, FontWeight.SemiBold, color = c.fg2, tabular = true) }
                } }
            }
            if (query.isNotEmpty() && shown.size == 1) item { FText(s.t("ui-pal-nothing", "q" to query), 13.sp, color = c.muted, modifier = Modifier.padding(10.dp)) }
        }
    }
}
