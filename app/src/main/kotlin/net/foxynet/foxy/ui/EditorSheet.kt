package net.foxynet.foxy.ui

import net.foxynet.foxy.logged
import net.foxynet.foxy.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.foxynet.foxy.app.Group
import net.foxynet.foxy.app.json
import net.foxynet.foxy.app.Latency
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.flat
import uniffi.foxy.FoxyCore
import uniffi.foxy.FoxyException
import uniffi.foxy.keyPair
import uniffi.foxy.publicKey
import uniffi.foxy.uuidV4
import java.security.SecureRandom

/** What the editor opens: a stored server, or a new one of a protocol. */
sealed interface EditTarget {
    data class Existing(val id: Long) : EditTarget
    data class New(val protocol: String, val group: Long = Group.MY_SERVERS) : EditTarget
}

/** [copyOf]: the subscription a server is copied from. Its servers can't be edited in place: Save adds a copy to My
 *  servers, which becomes the selection. */
private class Draft(val id: Long?, val group: Long, val protocol: String, val name: String, val doc: String, val country: String?, val overrides: String, val copyOf: String? = null, val source: String = name)

private fun issuesOf(j: String): Map<String, String> = json.parseToJsonElement(j).jsonArray.associate {
    it.jsonObject["field"]!!.jsonPrimitive.content to it.jsonObject["message"]!!.jsonPrimitive.content
}

/**
 * The server editor: core's form for the protocol as native fields, drill pages for
 * `Page` sections, [Test] · issues · Save at the bottom. Unsaved edits are never dropped silently.
 */
@Composable
fun EditorSheet(core: FoxyCore, target: EditTarget, onTest: suspend (protocol: String, doc: String, group: Long) -> Latency, servers: (List<String>) -> List<Pair<Long, String>>, onClose: () -> Unit, onSaved: (Long) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<Draft?>(null) }
    var form by remember { mutableStateOf<JsonArray?>(null) }
    // survives rotation and process death: the document as text
    var docText by rememberSaveable(target.toString()) { mutableStateOf<String?>(null) }
    var name by rememberSaveable(target.toString()) { mutableStateOf<String?>(null) }
    var issues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var tried by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // text, is error
    var testing by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var pages by rememberSaveable(target.toString()) { mutableStateOf(listOf<String>()) }
    LaunchedEffect(target) {
        val d = withContext(Dispatchers.IO) {
            when (target) {
                is EditTarget.Existing -> {
                    val sv = json.parseToJsonElement(core.server(target.id)).jsonObject
                    val group = sv["group"]!!.jsonPrimitive.content.toLong()
                    val sub = json.decodeFromString<List<Group>>(core.groups()).firstOrNull { it.id == group && it.sub != null }
                    val name = sv["name"]!!.jsonPrimitive.content
                    Draft(target.id.takeIf { sub == null }, if (sub == null) group else Group.MY_SERVERS, sv["protocol"]!!.jsonPrimitive.content,
                        if (sub == null) name else s.t("ui-ed-copy-name", "name" to name), sv["data"]!!.jsonArray[1].jsonPrimitive.content,
                        sv["country"]?.jsonPrimitive?.content?.takeIf { it != "null" }, sv["overrides"]?.toString().orEmpty(), sub?.name, name)
                }
                is EditTarget.New -> Draft(null, target.group, target.protocol, "", core.template(target.protocol), null, "")
            }
        }
        form = withContext(Dispatchers.IO) { json.parseToJsonElement(core.form(d.protocol)).jsonObject["sections"]!!.jsonArray }
        draft = d
        if (docText == null) docText = d.doc
        if (name == null) name = d.name
    }
    val d = draft
    val doc: JsonElement = docText?.let { json.parseToJsonElement(it) } ?: JsonObject(emptyMap())
    // a copy is unsaved from the start, as on desktop
    val dirty = d != null && (d.copyOf != null || name != d.name || json.parseToJsonElement(d.doc) != doc)
    // after a save attempt, issues follow the edits (core's cross-field validation)
    LaunchedEffect(docText, tried) {
        if (!tried || d == null) return@LaunchedEffect
        issues = withContext(Dispatchers.IO) { runCatching { issuesOf(core.validate(d.protocol, docText!!)) }.getOrDefault(issues) }
    }
    // inside the object, `publicKey(…)` and `servers(…)` would call its own members (endless recursion: the
    // WireGuard editor crashed); the outer functions are named here
    val listServers = servers
    val host = remember {
        object : FormHost {
            override fun generate(kind: String): String? = when (kind) {
                "Uuid" -> uuidV4(ByteArray(16).also { SecureRandom().nextBytes(it) })
                "KeyPair" -> keyPair(ByteArray(32).also { SecureRandom().nextBytes(it) }).first()
                else -> null
            }
            override fun publicKey(private: String): String? = if (private.isBlank()) null else uniffi.foxy.publicKey(private)
            override fun servers(protocols: List<String>) = listServers(protocols).filter { (id, _) -> id != draft?.id }
        }
    }
    val f = form
    // the open drill pages: labels of nested `Page` sections, looked up in the form
    fun findPage(sections: JsonArray, label: String): JsonObject? = sections.firstNotNullOfOrNull { e ->
        val o = e.jsonObject
        if (o["label"]?.jsonPrimitive?.content == label && o["layout"]?.jsonPrimitive?.content == "Page") o
        else o["fields"]?.jsonArray?.firstNotNullOfOrNull { fe ->
            val k = fe.jsonObject["kind"]
            if (k is JsonObject && "Page" in k && fe.jsonObject["label"]!!.jsonPrimitive.content == label)
                JsonObject(mapOf("label" to fe.jsonObject["label"]!!, "sections" to k["Page"]!!)) else null
        } ?: (o["sections"] as? JsonArray)?.let { findPage(it, label) }
    }
    val openPages = if (f == null) emptyList() else pages.mapNotNull { findPage(f, it) }
    val serverName = name.orEmpty().ifEmpty { s.t("ui-ed-unnamed") }
    val title = when {
        openPages.isNotEmpty() -> s.t(openPages.last()["label"]!!.jsonPrimitive.content)
        d == null -> s.t("ui-ed-edit")
        d.copyOf != null -> s.t("ui-ed-copy-of", "name" to d.source)
        d.id == null -> s.t("ui-ed-new")
        else -> serverName
    }
    val crumb = if (openPages.isEmpty()) null else (listOf(serverName) + openPages.dropLast(1).map { s.t(it["label"]!!.jsonPrimitive.content) }).joinToString(" › ")
    if (asking) DiscardDialog(serverName, onKeep = { asking = false }, onDiscard = { asking = false; onClose() })
    SheetFrame(
        title, onClose, fixedHeight = 768.dp,
        back = if (pages.isNotEmpty()) ({ pages = pages.dropLast(1) }) else null,
        canClose = { if (dirty) { asking = true; false } else true },
        crumb = crumb,
        titleExtra = {
            if (d != null && openPages.isEmpty()) FText(protocolLabel(s, d.protocol), 11.sp, FontWeight.SemiBold, color = c.fg2,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).border(1.dp, c.fieldBorder, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
        },
    ) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 12.dp)) {
            if (f == null || d == null) return@Column
            val onPage: (JsonObject) -> Unit = { pages = pages + it["label"]!!.jsonPrimitive.content }
            if (openPages.isEmpty()) {
                d.copyOf?.let { sub ->
                    Row(Modifier.padding(bottom = 14.dp).fillMaxWidth().flat(c, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 11.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FIcon(Icon.Duplicate, c.fg2, 15.dp)
                        FText(s.t("ui-ed-copy-banner", "sub" to sub), 12.sp, color = c.fg2, modifier = Modifier.weight(1f))
                    }
                }
                FText(s.t("ui-ed-name"), 12.sp, FontWeight.SemiBold, color = c.fg2)
                Box(Modifier.padding(top = 5.dp)) { TextBox(name.orEmpty(), s.t("ui-ed-name"), placeholder = s.t("ui-ed-name-ph")) { name = it } }
                FormSections(f, doc, issues, host, { docText = it.toString() }, onPage)
            } else {
                val page = openPages.last()
                val sections = page["sections"] as? JsonArray ?: JsonArray(listOf(JsonObject(page + ("layout" to JsonPrimitive("Inline")))))
                FormSections(sections, doc, issues, host, { docText = it.toString() }, onPage)
            }
        }
        if (d != null) {
            status?.let { (text, err) -> FText(text, 12.sp, color = if (err) c.err else c.ok, modifier = Modifier.padding(horizontal = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
            ActionBar {
                BarButton(s.t(if (testing) "ui-ed-testing" else "ui-ed-test"), primary = false, enabled = !testing) {
                    testing = true; status = null
                    scope.launch {
                        val r = runCatching { onTest(d.protocol, docText!!, d.group) }.onFailure { Log.i("latency", "editor test (${d.protocol}): failed: $it") }
                        testing = false
                        status = r.fold({ l ->
                            val ms = l.ms?.let { s.num(it.toString()) }
                            when {
                                ms == null -> s.t("ui-ed-test-failed") to true
                                // a TCP connect or ICMP echo only says the server answers
                                l.method == "TcpConnect" || l.method == "Icmp" -> s.t("ui-lat-partial-a11y", "ms" to ms, "method" to s.t(if (l.method == "Icmp") "ui-lat-tag-icmp" else "ui-lat-tag-tcp")) to false
                                else -> s.t("ui-ed-test-ok", "ms" to ms) to false
                            }
                        }, { e ->
                            if (e is FoxyException.Invalid) { issues = issuesOf(e.issuesJson); tried = true }
                            s.t("ui-ed-test-failed") to true
                        })
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (issues.isNotEmpty()) FText(s.t("ui-ed-issues", "n" to s.num(issues.size.toString())), 12.sp, FontWeight.SemiBold, color = c.err)
                }
                BarButton(s.t(if (d.id == null && d.copyOf == null) "ui-ed-add" else "ui-ed-save"), primary = true) {
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            val n = name.orEmpty().trim().ifEmpty { protocolLabel(s, d.protocol) }
                            // a copy becomes the selection (core's last target), which onSaved's reload picks up
                            runCatching { if (d.copyOf != null) core.saveCopy(d.group, n, d.protocol, docText!!, d.country, d.overrides) else core.saveServer(d.id, d.group, n, d.protocol, docText!!, d.country, d.overrides) }.logged("editor", if (d.copyOf != null) "save copy" else "save")
                        }
                        r.onSuccess { onSaved(it) }.onFailure { e ->
                            tried = true
                            if (e is FoxyException.Invalid) issues = issuesOf(e.issuesJson)
                            else status = s.t("ui-ed-test-failed") to true
                        }
                    }
                }
            }
        }
    }
}
