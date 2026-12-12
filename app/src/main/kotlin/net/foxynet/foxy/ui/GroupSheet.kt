package net.foxynet.foxy.ui

import net.foxynet.foxy.logged
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import net.foxynet.foxy.app.json
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.glass
import uniffi.foxy.FoxyCore

/**
 * The group editor ("Edit group" / "Edit subscription" / "New group"): name, the subscription's URL,
 * update interval, Update now and its last error, the Auto pseudo-server, and delete.
 * Limitation: group override pages (DNS/routing per group) and "Fetch through" aren't drawn yet.
 */
@Composable
fun GroupSheet(
    core: FoxyCore, id: Long?, servers: Int, usub: net.foxynet.foxy.app.UsubView?, usubActions: UsubActions, onLogout: (Long) -> Unit,
    onClose: () -> Unit, onRefresh: (Long) -> kotlinx.coroutines.Job, onDeleting: (keep: Boolean) -> Unit, onSaved: () -> Unit,
) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    var group by remember { mutableStateOf<JsonObject?>(null) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var interval by remember { mutableStateOf<Int?>(null) }
    var show by remember { mutableStateOf(true) }
    var retest by remember { mutableStateOf<Int?>(5) }
    var switchMs by remember { mutableStateOf("30") }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableStateOf(0) }
    var reveal by remember { mutableStateOf(false) }
    var updating by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<List<Any?>?>(null) } // what was loaded, for the unsaved-changes check
    var globalHours by remember { mutableStateOf(12) }
    LaunchedEffect(id, reloadKey) {
        if (id == null) { saved = listOf("", url, interval, show, retest, switchMs); return@LaunchedEffect }
        globalHours = withContext(Dispatchers.IO) { runCatching { json.parseToJsonElement(core.settings()).jsonObject["subscription_interval_hours"]?.jsonPrimitive?.intOrNull }.getOrNull() } ?: 12
        val g = withContext(Dispatchers.IO) { json.parseToJsonElement(core.groups()).jsonArray.map { it.jsonObject }.firstOrNull { it["id"]?.jsonPrimitive?.longOrNull == id } } ?: return@LaunchedEffect
        val first = group == null
        group = g
        if (!first) return@LaunchedEffect // a refresh only updates the status lines, not what is being typed
        name = g["name"]!!.jsonPrimitive.content
        (g["kind"] as? JsonObject)?.get("Subscription")?.jsonObject?.let { sub ->
            url = sub["url"]?.jsonPrimitive?.content.orEmpty()
            interval = sub["interval_hours"]?.jsonPrimitive?.intOrNull
        }
        g["auto"]?.jsonObject?.let { a ->
            show = a["show"]?.jsonPrimitive?.booleanOrNull ?: true
            retest = a["retest_minutes"]?.jsonPrimitive?.intOrNull
            switchMs = a["switch_ms"]?.jsonPrimitive?.content ?: "30"
        }
        saved = listOf(name, url, interval, show, retest, switchMs)
    }
    val sub = (group?.get("kind") as? JsonObject)?.get("Subscription")?.jsonObject
    val builtin = id == net.foxynet.foxy.app.Group.MY_SERVERS
    val title = when { id == null -> s.t("ui-grp-new"); sub != null -> s.t("ui-grp-edit-sub"); else -> s.t("ui-grp-edit") }
    val msOk = switchMs.toIntOrNull()?.takeIf { it >= 0 } != null
    val urlOk = sub == null || url.trim().startsWith("https://")
    val canSave = name.isNotBlank() && msOk && urlOk
    val dirty = saved != null && saved != listOf(name, url, interval, show, retest, switchMs)
    val urlDirty = sub != null && url.trim() != sub["url"]?.jsonPrimitive?.content

    fun save() = scope.launch {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                if (id == null) { core.createGroup(name.trim()); return@runCatching }
                core.renameGroup(id, name.trim())
                if (sub != null) {
                    if (url.trim() != sub["url"]?.jsonPrimitive?.content) core.setSubscriptionUrl(id, url.trim())
                    core.setSubscriptionInterval(id, interval?.toUInt())
                }
                val auto = JsonObject(mapOf("show" to JsonPrimitive(show), "retest_minutes" to (retest?.let { JsonPrimitive(it) } ?: JsonNull), "switch_ms" to JsonPrimitive(switchMs.toInt())))
                core.setGroupAuto(id, auto.toString())
            }
        }
        r.logged("groups", "save").fold({ onSaved() }, { error = it.message })
    }

    if (asking) DiscardDialog(name, onKeep = { asking = false }, onDiscard = { asking = false; onClose() })
    SheetFrame(title, onClose, maxHeight = 2000.dp, canClose = { if (dirty) { asking = true; false } else true }) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sub != null && usub != null && id != null) {
                usub.announcement?.let { AnnouncementCard(id, it, usubActions) }
                if (usub.hasAccount || usub.login) AccountCard(usub, usubActions)
            }
            Label(s.t("ui-ed-name"))
            TextBox(name, s.t("ui-ed-name"), placeholder = s.t("ui-grp-name-ph"), error = name.isBlank()) { name = it }
            (if (builtin) "ui-grp-builtin-hint" else if (sub != null) "ui-grp-name-sub-hint" else null)?.let { FText(s.t(it), 11.sp, color = c.muted) }
            if (sub != null) {
                Label(s.t("ui-grp-url"))
                TextBox(url, s.t("ui-grp-url"), mono = true, hidden = !reveal, error = !urlOk,
                    trailing = { RoundButton(if (reveal) Icon.EyeOff else Icon.Eye, s.t(if (reveal) "ui-ed-hide" else "ui-ed-show", "field" to s.t("ui-grp-url")), 36.dp, tint = c.muted, iconSize = 17.dp) { reveal = !reveal } }) { url = it }
                FText(s.t(if (urlOk) "ui-grp-url-hint" else "ui-grp-url-https"), 11.sp, color = if (urlOk) c.muted else c.err)
                Label(s.t("ui-grp-update"))
                val provider = sub["meta"]?.jsonObject?.get("update_interval_hours")?.jsonPrimitive?.intOrNull
                // 0 = never automatically (core's "Manually"): the user's way to stop fetches on every app open
                val opts = listOf("" to s.t("ui-grp-upd-provider", "hours" to s.num((provider ?: globalHours).toString()))) +
                    listOf(1, 6, 24).map { it.toString() to s.t("ui-grp-every-h", "hours" to s.num(it.toString())) } + ("0" to s.t("ui-update-manual"))
                Dropdown(s.t("ui-grp-update"), opts, interval?.toString() ?: "") { interval = it.toIntOrNull() }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // fetches the saved URL: save an edited one first
                    Pill(s.t(if (updating) "ui-grp-updating" else "ui-grp-update"), c.flat, c.fg.copy(alpha = if (updating || urlDirty) 0.4f else 1f), c.fieldBorder) {
                        if (updating || urlDirty) return@Pill
                        updating = true
                        scope.launch { onRefresh(id!!).join(); updating = false; reloadKey++ }
                    }
                    sub["last_error"]?.jsonPrimitive?.content?.takeIf { it != "null" }?.let {
                        FText(s.t("ui-grp-last-error", "error" to it), 12.sp, color = c.err, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
            }
            error?.let { FText(it, 12.sp, color = c.err, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            if (id != null && usub?.login == true) {
                Label(s.t("usub-logout"))
                if (usub.loggedOut) {
                    FText(s.t("usub-logged-out-d"), 11.sp, color = c.muted)
                    Pill(s.t("usub-login-again"), c.flat, c.fg, c.fieldBorder) { usubActions.loginAgain(id) }
                } else {
                    FText(s.t("usub-logout-d"), 11.sp, color = c.muted)
                    // sent once; no dialog: the servers stay and "Log in again" undoes it
                    Pill(s.t("usub-logout"), c.flat, c.err, c.fieldBorder) { onLogout(id) }
                }
            }
            if (id != null && !builtin) {
                Label(s.t("ui-grp-danger"))
                Pill(s.t(if (sub != null) "ui-grp-delete-sub" else "ui-grp-delete"), c.flat, c.err, c.fieldBorder) { deleting = true }
            }
        }
        ActionBar {
            BarButton(s.t("ui-cancel"), primary = false, modifier = Modifier.weight(1f), onClick = onClose)
            BarButton(s.t(if (id == null) "ui-grp-create" else "ui-ed-save"), primary = true, enabled = canSave, modifier = Modifier.weight(1f)) { save() }
        }
    }
    if (deleting && id != null) {
        val assets = java.io.File(androidx.compose.ui.platform.LocalContext.current.filesDir, "assets")
        DeleteGroupDialog(name, servers, sub != null, onCancel = { deleting = false }) { keep ->
            scope.launch {
                onDeleting(keep)
                withContext(Dispatchers.IO) { runCatching { core.deleteGroup(id, keep); net.foxynet.foxy.vpn.Geo.prune(core, assets) }.logged("groups", "delete") }.fold({ onSaved() }, { error = it.message; deleting = false })
            }
        }
    }
}

@Composable
private fun Label(text: String) = FText(text, 12.sp, FontWeight.SemiBold, color = Foxy.colors.fg2, modifier = Modifier.padding(top = 10.dp).semantics { heading() })

/** ui-grp-del-q: a user group asks what happens to its servers; a subscription's go with it. */
@Composable
private fun DeleteGroupDialog(name: String, n: Int, subscription: Boolean, onCancel: () -> Unit, onDelete: (keep: Boolean) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val q = if (subscription) s.t("ui-grp-del-sub-q", "name" to name) else s.t("ui-grp-del-q", "name" to name)
    Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, RoundedCornerShape(20.dp))
                .background(c.bg.copy(alpha = 0.9f), RoundedCornerShape(20.dp)).padding(20.dp).semantics { paneTitle = q },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FText(q, 17.sp, FontWeight.SemiBold)
            if (subscription) {
                FText(s.t("ui-grp-del-sub-d", "n" to n.toString()), 13.sp, color = c.fg2, lineHeight = 19.sp)
                DangerButton(s.t("ui-grp-delete-sub")) { onDelete(false) }
            } else {
                if (n > 0) {
                    FText(s.t("ui-grp-del-what", "n" to n.toString()), 13.sp, color = c.fg2, lineHeight = 19.sp)
                    BarButton(s.t("ui-grp-move-mine"), primary = true, modifier = Modifier.fillMaxWidth()) { onDelete(true) }
                    DangerButton(s.t("ui-grp-del-both")) { onDelete(false) }
                } else {
                    DangerButton(s.t("ui-grp-delete")) { onDelete(true) }
                }
            }
            BarButton(s.t("ui-cancel"), primary = false, modifier = Modifier.fillMaxWidth(), onClick = onCancel)
        }
    }
}

/** A destructive action: red text on the flat surface (never the primary style). */
@Composable
internal fun DangerButton(text: String, onClick: () -> Unit) {
    val c = Foxy.colors
    val shape = RoundedCornerShape(14.dp)
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(c.flat).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { FText(text, 14.sp, FontWeight.SemiBold, color = c.err) }
}
