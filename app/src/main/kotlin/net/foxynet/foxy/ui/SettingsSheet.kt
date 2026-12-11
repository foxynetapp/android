package net.foxynet.foxy.ui

import net.foxynet.foxy.logged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import net.foxynet.foxy.ui.theme.GlassLevel
import net.foxynet.foxy.ui.theme.LocalHaze
import net.foxynet.foxy.ui.theme.flat
import net.foxynet.foxy.ui.theme.glass
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import net.foxynet.foxy.R
import net.foxynet.foxy.app.json
import net.foxynet.foxy.ui.theme.Foxy
import uniffi.foxy.FoxyCore
import uniffi.foxy.FoxyException

/** Settings Android can't act on, left out (hidden, not greyed out);
 * so is Keep on top, drawn by no shell here (a phone app has no window to keep there). Allow LAN and its ports
 * stay: the engines open them beside the TUN. */
private val NOT_ON_ANDROID = setOf("/start_on_login", "/shortcuts", "/kill_switch_lan", "/kill_switch_at_boot")

/**
 * Choices Android can't run: no unprivileged ICMP ping socket yet; no system-wide proxy outside a VPN (Local proxy
 * runs: the engine alone, its ports on this phone or the LAN, no VPN interface).
 */
private val CHOICES_NOT_ON_ANDROID = mapOf("/latency_method" to setOf("Icmp"), "/traffic_mode" to setOf("SystemProxy"))

/**
 * Settings: core's settings form with a search box; every change is saved at once
 * (issues from core shown on the field). Language and theme apply immediately.
 */
@Composable
fun SettingsSheet(core: FoxyCore, onClose: () -> Unit, onLanguage: (String) -> Unit, onTheme: (String) -> Unit, openPerApp: () -> Unit, openNotices: () -> Unit, initialQuery: String = "", onRunChanged: () -> Unit = {}, rootScroll: ScrollState = rememberScrollState()) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf<JsonArray?>(null) }
    var doc by remember { mutableStateOf<JsonElement>(JsonObject(emptyMap())) }
    var issues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var query by remember { mutableStateOf(initialQuery) }
    val pages = remember { mutableStateListOf<JsonObject>() }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val lanAddr = remember { net.foxynet.foxy.app.lanIp(ctx) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            form = json.parseToJsonElement(core.settingsForm()).jsonObject["sections"]!!.jsonArray
            doc = json.parseToJsonElement(core.settings())
        }
    }
    // l3_routing, tun_core and the LAN proxy change how a session runs: a saved change reconnects at once
    fun runKey(d: JsonElement) = (d as? JsonObject)?.let {
        listOf("l3_routing", "tun_core", "allow_lan", "port_mode", "mixed_port", "socks_port", "http_port", "proxy_user", "proxy_password").map { k -> it[k]?.toString() }
    }
    var savedRun by remember { mutableStateOf<List<String?>?>(null) }
    LaunchedEffect(doc) {
        if (form == null) return@LaunchedEffect
        if (savedRun == null) { savedRun = runKey(doc); return@LaunchedEffect }
        delay(400) // typing settles
        val r = withContext(Dispatchers.IO) { runCatching { core.saveSettings(doc.toString()) }.logged("settings", "save") }
        if (r.isSuccess && runKey(doc) != savedRun) { savedRun = runKey(doc); onRunChanged() }
        issues = (r.exceptionOrNull() as? FoxyException.Invalid)?.let { e ->
            json.parseToJsonElement(e.issuesJson).jsonArray.associate { it.jsonObject["field"]!!.jsonPrimitive.content to it.jsonObject["message"]!!.jsonPrimitive.content }
        }.orEmpty()
        (doc as? JsonObject)?.get("theme")?.jsonPrimitive?.content?.let(onTheme)
    }
    val host = remember { object : FormHost {
        override fun generate(kind: String): String? = null
        override fun publicKey(private: String): String? = null
        override fun servers(protocols: List<String>) = emptyList<Pair<Long, String>>()
    } }
    val title = if (pages.isEmpty()) s.t("ui-settings") else s.t(pages.last()["label"]!!.jsonPrimitive.content)
    // the root page keeps its place under a drill page (its own state, not attached meanwhile) and across Per-app or
    // Notices (hoisted): restored once the form is drawn, since the empty first frames would clamp it to the top
    val pageScroll = key(pages.size) { rememberScrollState() }
    val restoreTo = remember { rootScroll.value }
    LaunchedEffect(form != null && doc is JsonObject && (doc as JsonObject).isNotEmpty()) {
        if (form != null && restoreTo > 0) { withFrameNanos { }; rootScroll.scrollTo(restoreTo) }
    }
    SheetFrame(title, onClose, maxHeight = 2000.dp, back = if (pages.isNotEmpty()) ({ pages.removeAt(pages.lastIndex) }) else null) {
        val f = form ?: return@SheetFrame
        Column(Modifier.weight(1f, fill = false).verticalScroll(if (pages.isEmpty()) rootScroll else pageScroll).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            if (pages.isEmpty()) {
                TextBox(query, s.t("ui-set-search"), placeholder = s.t("ui-set-search")) { query = it }
                // through the doc too, so this sheet's next save keeps the choice
                Language(s) { doc = JsonObject((doc as? JsonObject).orEmpty() + ("language" to JsonPrimitive(it))); onLanguage(it) }
            }
            val shown = lanHint(withoutShellDrawn(if (pages.isEmpty()) filter(f, query.trim(), s) else pageSections(pages.last())), doc, s, lanAddr)
            if (shown.isEmpty()) FText(s.t("ui-set-no-match", "a" to s.t("ui-set-l3-ip"), "b" to s.t("ui-set-sing-box")), 13.sp, color = c.muted, modifier = Modifier.padding(top = 14.dp))
            FormSections(shown, doc, issues, host, { doc = it }, { pages.add(it) })
            if (pages.isEmpty() && query.isBlank()) AndroidRows(openPerApp, openNotices)
            if (pages.isEmpty()) {
                Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(s.t("ui-set-reset"), c.flat, c.fg, c.fieldBorder) {
                        scope.launch { withContext(Dispatchers.IO) { core.resetSettings(); doc = json.parseToJsonElement(core.settings()) } }
                    }
                }
            }
        }
    }
}

/** A drilled-into page: a `Page` field's sections, or a section laid out as a page (Settings › Routing's rules). */
private fun pageSections(p: JsonObject): JsonArray =
    p["sections"] as? JsonArray ?: JsonArray(listOf(JsonObject(p + ("layout" to JsonPrimitive("Inline")))))

/** Fields core leaves to the shell (settings_form docs): language has its own control at the top; the
 * specific auto-connect server, shortcuts and remote rule sets are not drawn on Android yet. */
private val SHELL_DRAWN = setOf("/language", "/auto_connect_server", "/shortcuts", "/rule_sets", "/keep_on_top")

private fun withoutShellDrawn(sections: JsonArray): JsonArray = JsonArray(sections.map { e ->
    val sec = e.jsonObject
    val fields = sec["fields"]?.jsonArray ?: return@map sec
    JsonObject(sec + ("fields" to JsonArray(fields.mapNotNull { e2 ->
        val f = e2.jsonObject
        val key = f["key"]?.jsonPrimitive?.content
        val drop = CHOICES_NOT_ON_ANDROID[key]
        when {
            key in SHELL_DRAWN || key in NOT_ON_ANDROID -> null
            drop != null -> JsonObject(f + ("kind" to JsonObject(mapOf("Choice" to JsonArray(f["kind"]!!.jsonObject["Choice"]!!.jsonArray.filter { it.jsonObject["value"]!!.jsonPrimitive.content !in drop })))))
            else -> f
        }
    })))
})

/** With LAN connections on, Allow LAN's hint says where other devices reach the ports (core's `-on` string). */
private fun lanHint(sections: JsonArray, doc: JsonElement, s: Strings, ip: String?): JsonArray {
    val d = doc as? JsonObject ?: return sections
    if (d["allow_lan"]?.jsonPrimitive?.booleanOrNull != true || ip == null) return sections
    val mixed = d["port_mode"]?.jsonPrimitive?.contentOrNull != "Separate"
    val addr = if (mixed) "$ip:${d["mixed_port"]?.jsonPrimitive?.content}" else "$ip:${d["socks_port"]?.jsonPrimitive?.content}, ${d["http_port"]?.jsonPrimitive?.content}"
    val on = s.t("ui-set-allow-lan-on", "addr" to addr)
    return JsonArray(sections.map { e ->
        val sec = e.jsonObject
        val fields = sec["fields"]?.jsonArray ?: return@map sec
        JsonObject(sec + ("fields" to JsonArray(fields.map { f ->
            // Strings.t gives back text it has no id for, so the hint can carry the sentence itself
            if (f.jsonObject["key"]?.jsonPrimitive?.content == "/allow_lan") JsonObject(f.jsonObject + ("hint" to JsonPrimitive(on))) else f
        })))
    })
}

/** Search: sections whose label, field labels or choice labels match; pages search inside too. */
private fun filter(sections: JsonArray, q: String, s: Strings): JsonArray {
    if (q.isEmpty()) return sections
    fun hit(id: String?) = id != null && s.t(id).contains(q, ignoreCase = true)
    fun fieldHit(f: JsonObject): Boolean = hit(f["label"]?.jsonPrimitive?.content) || hit(f["hint"]?.jsonPrimitive?.content.takeIf { it != "null" }) ||
        (f["kind"] as? JsonObject)?.values?.firstOrNull()?.let { v -> (v as? JsonArray)?.any { (it as? JsonObject)?.get("label")?.let { l -> hit(l.jsonPrimitive.content) } == true } } == true
    val out = mutableListOf<JsonElement>()
    for (sec in sections.map { it.jsonObject }) {
        val fields = sec["fields"]!!.jsonArray.map { it.jsonObject }
        val matched = if (hit(sec["label"]?.jsonPrimitive?.content)) fields else fields.filter(::fieldHit)
        if (matched.isNotEmpty()) out += JsonObject(sec + mapOf("fields" to JsonArray(matched), "layout" to JsonPrimitive("Inline")))
        // a page's own fields (Settings › Routing's) show inline when they match, not only the page's row
        for (f in fields) if (f !in matched) ((f["kind"] as? JsonObject)?.get("Page") as? JsonArray)?.let { out.addAll(filter(it, q, s)) }
    }
    return JsonArray(out)
}

/** The bundled locales: code, native name, flag (US for English, Iran for Persian). */
private val LANGUAGES = listOf(Triple("en", "English", "us"), Triple("fa", "فارسی", "ir"))

/** The bundled locales as a select, each with its flag. */
@Composable
private fun Language(s: Strings, onLanguage: (String) -> Unit) {
    val c = Foxy.colors
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FText(s.t("ui-set-language"), 12.sp, FontWeight.SemiBold, color = c.fg2)
        Dropdown(s.t("ui-set-language"), LANGUAGES.map { it.first to it.second }, s.locale,
            lead = { code -> Flag(LANGUAGES.first { it.first == code }.third, s, 22.dp) }) { onLanguage(it) }
    }
}

/** First launch (no language saved yet): the bundled locales as flat rows on one glass card; closing it keeps the current one. */
@Composable
fun LanguagePrompt(s: Strings, onPick: (String) -> Unit) {
    val c = Foxy.colors
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp)
    androidx.compose.ui.window.Dialog(onDismissRequest = { onPick(s.locale) }) {
        Column(
            Modifier.fillMaxWidth().glass(c, LocalHaze.current, GlassLevel.Strong, shape)
                .background(c.bg.copy(alpha = 0.9f), shape).padding(20.dp).semantics { paneTitle = s.t("ui-set-language") },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FText(s.t("ui-set-language"), 18.sp, FontWeight.SemiBold, modifier = Modifier.padding(bottom = 4.dp))
            for ((code, name, flag) in LANGUAGES) {
                val row = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).flat(c, row).clickable(role = Role.Button) { onPick(code) }.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Flag(flag, s, 28.dp)
                    FText(name, 15.sp, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (code == s.locale) FIcon(Icon.Check, c.fg2, 16.dp)
                }
            }
        }
    }
}
