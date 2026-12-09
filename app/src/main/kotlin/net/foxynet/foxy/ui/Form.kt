package net.foxynet.foxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.ui.theme.Fonts
import net.foxynet.foxy.ui.theme.flat

/** JSON pointer get/set over core's documents (forms address fields as `/stream/security/sni`). */
object Ptr {
    private fun parts(p: String) = p.trim('/').split('/').filter { it.isNotEmpty() }.map { it.replace("~1", "/").replace("~0", "~") }

    fun get(doc: JsonElement?, p: String): JsonElement? {
        var e: JsonElement? = doc
        for (k in parts(p)) e = when (e) {
            is JsonObject -> e[k]
            is JsonArray -> k.toIntOrNull()?.let { e.getOrNull(it) }
            else -> return null
        }
        return e
    }

    fun set(doc: JsonElement, p: String, v: JsonElement?): JsonElement {
        val ks = parts(p)
        if (ks.isEmpty()) return v ?: JsonNull
        fun go(e: JsonElement?, i: Int): JsonElement? {
            val k = ks[i]
            val last = i == ks.lastIndex
            return when (e) {
                is JsonArray -> {
                    val idx = k.toInt()
                    JsonArray(e.toMutableList().also { l -> val nv = if (last) v else go(l.getOrNull(idx), i + 1); if (nv == null) l.removeAt(idx) else l[idx] = nv })
                }
                else -> {
                    val m = (e as? JsonObject)?.toMutableMap() ?: mutableMapOf()
                    val nv = if (last) v else go(m[k], i + 1)
                    if (nv == null || nv == JsonNull) m.remove(k) else m[k] = nv
                    JsonObject(m)
                }
            }
        }
        return go(doc, 0) ?: JsonObject(emptyMap())
    }
}

private fun JsonElement?.str(): String = when (this) {
    null, JsonNull -> ""
    is JsonPrimitive -> contentOrNull.orEmpty()
    else -> toString()
}

private fun visible(w: JsonElement?, doc: JsonElement): Boolean {
    val o = w as? JsonObject ?: return true
    val v = Ptr.get(doc, o["key"]!!.jsonPrimitive.content).str()
    return o["any_of"]!!.jsonArray.any { it.jsonPrimitive.content == v }
}

/** Callbacks the form needs from the shell. */
interface FormHost {
    fun generate(kind: String): String?
    fun publicKey(private: String): String?
    /** Stored servers a `Server` field may pick (id to name), by protocol. */
    fun servers(protocols: List<String>): List<Pair<Long, String>>
}

/**
 * Renders a core `FormSchema` as native fields (no JSON editors): inline sections with headings, `Page`
 * sections as drill rows into [onPage]. [issues] maps field keys to Fluent ids.
 */
@Composable
fun FormSections(
    sections: JsonArray, doc: JsonElement, issues: Map<String, String>, host: FormHost,
    onChange: (JsonElement) -> Unit, onPage: (JsonObject) -> Unit, prefix: String = "",
) {
    val s = LocalStrings.current
    val c = Foxy.colors
    for (sec in sections.map { it.jsonObject }) {
        if (!visible(sec["visible_when"], doc)) continue
        if (sec["layout"]?.jsonPrimitive?.content == "Page") {
            DrillRow(s.t(sec["label"]!!.jsonPrimitive.content), summary(sec, doc, s), hasIssue(sec, issues, prefix)) { onPage(sec) }
            continue
        }
        val fields = sec["fields"]!!.jsonArray.map { it.jsonObject }.filter { visible(it["visible_when"], doc) }
        if (fields.isEmpty()) continue // nothing left to show (a platform left its fields out): no bare heading
        Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val label = sec["label"]?.jsonPrimitive?.contentOrNull
            if (!label.isNullOrEmpty()) FText(s.t(label).uppercase(), 11.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.6.sp, modifier = Modifier.semantics { heading() })
            var skip = false
            for ((idx, f) in fields.withIndex()) {
                if (skip) { skip = false; continue }
                val key = f["key"]!!.jsonPrimitive.content
                val next = fields.getOrNull(idx + 1)
                // address and port side by side
                if (next != null && key.substringAfterLast('/') in setOf("host", "address", "server") && next["key"]!!.jsonPrimitive.content.endsWith("/port")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.weight(2f)) { FieldView(f, doc, issues, host, onChange, onPage, prefix) }
                        Box(Modifier.weight(1f)) { FieldView(next, doc, issues, host, onChange, onPage, prefix) }
                    }
                    skip = true
                    continue
                }
                FieldView(f, doc, issues, host, onChange, onPage, prefix)
            }
        }
    }
}

@Composable
private fun FieldView(
    f: JsonObject, doc: JsonElement, issues: Map<String, String>, host: FormHost,
    onChange: (JsonElement) -> Unit, onPage: (JsonObject) -> Unit, prefix: String,
) {
    val s = LocalStrings.current
    val c = Foxy.colors
    val key = f["key"]!!.jsonPrimitive.content
    val label = s.t(f["label"]!!.jsonPrimitive.content) + if (f["required"]?.jsonPrimitive?.booleanOrNull == true) " *" else ""
    val kind = f["kind"]!!
    val value = Ptr.get(doc, key)
    val issue = issues[prefix + key]?.let { s.t(it) }
    f["heading"]?.jsonPrimitive?.contentOrNull?.let { FText(s.t(it), 13.sp, FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp).semantics { heading() }) }
    fun set(v: JsonElement?) = onChange(Ptr.set(doc, key, v))
    val tag = (kind as? JsonObject)?.keys?.firstOrNull() ?: kind.jsonPrimitive.content
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        when (tag) {
            "Toggle" -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                FText(label, 14.sp, FontWeight.Medium, modifier = Modifier.weight(1f))
                Switch(
                    (value as? JsonPrimitive)?.booleanOrNull == true, { set(JsonPrimitive(it)) },
                    Modifier.semantics { contentDescription = label },
                    colors = SwitchDefaults.colors(checkedTrackColor = c.ok, checkedThumbColor = c.bg, uncheckedTrackColor = c.raised, uncheckedThumbColor = c.muted, uncheckedBorderColor = c.border),
                )
            }
            "Choice" -> {
                FieldLabel(label)
                val opts = kind.jsonObject["Choice"]!!.jsonArray.map { it.jsonObject["value"]!!.jsonPrimitive.content to s.t(it.jsonObject["label"]!!.jsonPrimitive.content) }
                if (key in DROPDOWNS) Dropdown(label, opts, value.str()) { set(JsonPrimitive(it)) }
                else if (opts.size <= 4) Segmented(opts, value.str()) { set(JsonPrimitive(it)) }
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((v, l) in opts) Chip(l, value.str() == v) { set(JsonPrimitive(v)) }
                }
            }
            "Flags" -> {
                FieldLabel(label)
                val on = (value as? JsonArray)?.map { it.str() }.orEmpty()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (ch in kind.jsonObject["Flags"]!!.jsonArray.map { it.jsonObject }) {
                        val v = ch["value"]!!.jsonPrimitive.content
                        Chip(s.t(ch["label"]!!.jsonPrimitive.content), v in on, multi = true) {
                            set(JsonArray((if (v in on) on - v else on + v).map(::JsonPrimitive)))
                        }
                    }
                }
            }
            "Integer" -> {
                FieldLabel(label)
                val o = kind.jsonObject["Integer"]!!.jsonObject
                var text by remember(key) { mutableStateOf(value.str()) }
                if (text.toLongOrNull()?.toString() != value.str() && value.str().isNotEmpty() && text != "-") text = value.str()
                TextBox(text, label, KeyboardType.Number, mono = true, error = issue != null) { t ->
                    text = t.filter { it.isDigit() || it == '-' }
                    // out-of-range values are stored too: core's validation names the problem on the field
                    text.toLongOrNull().let { n -> if (text.isEmpty()) set(null) else if (n != null) set(JsonPrimitive(n)) }
                }
            }
            "TextList" -> {
                FieldLabel(label)
                val list = (value as? JsonArray)?.map { it.str() }.orEmpty()
                var text by remember(key) { mutableStateOf(list.joinToString(", ")) }
                // follow outside changes (reset, import) without fighting the user's typing
                if (text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() } != list) text = list.joinToString(", ")
                TextBox(text, label, mono = true, error = issue != null) { t ->
                    text = t
                    set(JsonArray(t.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.map(::JsonPrimitive)).takeIf { it.isNotEmpty() })
                }
            }
            "Page" -> DrillRow(label) { onPage(buildJsonObject { put("label", f["label"]!!); put("fields", JsonArray(emptyList())); put("sections", kind.jsonObject["Page"]!!) }) }
            "List" -> ListField(label, kind.jsonObject["List"]!!.jsonArray, key, value, issues, host, ::set, onPage, prefix)
            "Server" -> {
                FieldLabel(label)
                val protocols = kind.jsonObject["Server"]!!.jsonObject["protocols"]!!.jsonArray.map { it.jsonPrimitive.content }
                val cur = (value as? JsonPrimitive)?.longOrNull
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(s.t("ui-ed-secret-ph"), cur == null) { set(null) }
                    for ((id, name) in host.servers(protocols)) Chip(name, cur == id) { set(JsonPrimitive(id)) }
                }
            }
            "Rules" -> RulesField(label, kind.jsonObject["Rules"]!!.jsonObject, value, ::set)
            else -> { // Text, Secret
                FieldLabel(label)
                val secret = tag == "Secret"
                var shown by remember { mutableStateOf(!secret) }
                val gen = f["generate"]?.jsonPrimitive?.contentOrNull
                TextBox(
                    value.str(), label, mono = secret || key.endsWith("id") || key.endsWith("key"), hidden = !shown, error = issue != null,
                    placeholder = f["placeholder"]?.jsonPrimitive?.contentOrNull?.let { s.t(it) } ?: if (secret) s.t("ui-ed-secret-ph") else null,
                    trailing = if (secret) ({ RoundButton(if (shown) Icon.EyeOff else Icon.Eye, s.t(if (shown) "ui-ed-hide" else "ui-ed-show", "field" to label), 36.dp, tint = c.muted, iconSize = 17.dp) { shown = !shown } }) else null,
                ) { set(JsonPrimitive(it).takeIf { _ -> it.isNotEmpty() }) }
                if (gen != null) TextLink(s.t(if (gen == "KeyPair") "ui-ed-generate-keys" else "ui-ed-generate-uuid")) { host.generate(gen)?.let { set(JsonPrimitive(it)) } }
                if (gen == "KeyPair") host.publicKey(value.str())?.let { pk ->
                    FText(s.t("ui-ed-public-key") + ": " + pk, 11.sp, color = c.muted, mono = true)
                }
            }
        }
        f["hint"]?.jsonPrimitive?.contentOrNull?.let { if (tag != "Toggle" || true) FText(s.t(it), 11.sp, color = c.muted, lineHeight = 15.sp) }
        if (issue != null) FText(issue, 12.sp, color = c.err, modifier = Modifier.semantics { error(issue) })
    }
}

/** Choices drawn as a select instead of segments or chips. */
private val DROPDOWNS = setOf("/auto_connect")

@Composable
private fun FieldLabel(text: String) {
    FText(text, 12.sp, FontWeight.SemiBold, color = Foxy.colors.fg2)
}

@Composable
fun TextBox(
    text: String, label: String, keyboard: KeyboardType = KeyboardType.Text, mono: Boolean = false, hidden: Boolean = false,
    placeholder: String? = null, error: Boolean = false, trailing: (@Composable () -> Unit)? = null, onText: (String) -> Unit,
) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val shape = RoundedCornerShape(12.dp)
    BasicTextField(
        text, onText,
        Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(shape).background(c.field)
            .border(if (error) 1.5.dp else 1.dp, if (error) c.err else c.fieldBorder, shape)
            .semantics { contentDescription = label },
        textStyle = TextStyle(color = c.fg, fontSize = 14.sp, fontFamily = if (mono) Fonts.mono else fontFor(s)),
        singleLine = true,
        // addresses, keys and links: no autocorrect, no learning from what is typed
        keyboardOptions = KeyboardOptions(
            keyboardType = if (hidden || mono) KeyboardType.Password.takeIf { hidden } ?: KeyboardType.Uri.takeIf { keyboard == KeyboardType.Text } ?: keyboard else keyboard,
            autoCorrectEnabled = !mono && !hidden,
        ),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        cursorBrush = SolidColor(c.fg),
        decorationBox = { inner ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(start = 12.dp, end = if (trailing == null) 12.dp else 0.dp, top = 13.dp, bottom = 13.dp)) {
                    if (text.isEmpty() && placeholder != null) FText(placeholder, 14.sp, color = c.muted, maxLines = 1)
                    inner()
                }
                trailing?.invoke()
            }
        },
    )
}

@Composable
fun DrillRow(label: String, value: String? = null, issue: Boolean = false, onClick: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 56.dp).flat(c, RoundedCornerShape(12.dp))
            .then(if (issue) Modifier.border(1.dp, c.err, RoundedCornerShape(12.dp)) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            FText(label, 14.sp, FontWeight.Medium)
            if (!value.isNullOrEmpty()) FText(value, 12.sp, color = c.muted, maxLines = 1)
        }
        if (issue) Box(Modifier.padding(end = 8.dp).size(8.dp).clip(RoundedCornerShape(4.dp)).background(c.err).semantics { contentDescription = s.t("ui-ed-issues", "n" to "1") })
        FIcon(if (s.rtl) Icon.ChevronLeft else Icon.ChevronRight, c.muted, 16.dp)
    }
}

/** A drill row's summary: the page's first few set values (choice labels, not raw values). */
private fun summary(sec: JsonObject, doc: JsonElement, s: Strings): String {
    fun fields(o: JsonObject): List<JsonObject> = o["fields"]?.jsonArray?.map { it.jsonObject }.orEmpty() +
        o["sections"]?.jsonArray?.flatMap { fields(it.jsonObject) }.orEmpty()
    return fields(sec).filter { visible(it["visible_when"], doc) }.mapNotNull { f ->
        val v = Ptr.get(doc, f["key"]!!.jsonPrimitive.content) ?: return@mapNotNull null
        val kind = f["kind"]
        when {
            kind is JsonObject && "Choice" in kind -> kind["Choice"]!!.jsonArray.firstOrNull { it.jsonObject["value"]!!.jsonPrimitive.content == v.str() }
                ?.let { s.t(it.jsonObject["label"]!!.jsonPrimitive.content) }
            kind is JsonPrimitive && kind.content == "Secret" -> null
            kind is JsonPrimitive && kind.content == "Toggle" -> null
            v is JsonPrimitive -> v.str().takeIf { it.isNotEmpty() }
            else -> null
        }
    }.take(3).joinToString(" · ")
}

private fun hasIssue(sec: JsonObject, issues: Map<String, String>, prefix: String): Boolean {
    fun keys(o: JsonObject): List<String> = o["fields"]?.jsonArray?.map { it.jsonObject["key"]!!.jsonPrimitive.content }.orEmpty() +
        o["sections"]?.jsonArray?.flatMap { keys(it.jsonObject) }.orEmpty()
    val ks = keys(sec).map { prefix + it }
    return issues.keys.any { i -> ks.any { i == it || i.startsWith("$it/") } }
}

/** A list of records (OpenVPN remotes): each item is its own small form; add and remove. */
@Composable
private fun ListField(
    label: String, itemFields: JsonArray, key: String, value: JsonElement?, issues: Map<String, String>, host: FormHost,
    set: (JsonElement?) -> Unit, onPage: (JsonObject) -> Unit, prefix: String,
) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val items = (value as? JsonArray).orEmpty()
    FieldLabel(label)
    items.forEachIndexed { i, item ->
        Column(Modifier.fillMaxWidth().flat(c).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FText("#${s.num((i + 1).toString())}", 12.sp, FontWeight.SemiBold, color = c.muted, modifier = Modifier.weight(1f))
                RoundButton(Icon.Trash, s.t("ui-ed-remove", "item" to "#${i + 1}"), 48.dp, tint = c.muted, iconSize = 16.dp) { set(JsonArray(items.filterIndexed { j, _ -> j != i }).takeIf { it.isNotEmpty() }) }
            }
            val section = JsonArray(listOf(buildJsonObject { put("id", JsonPrimitive("item")); put("label", JsonPrimitive("")); put("fields", itemFields); put("layout", JsonPrimitive("Inline")) }))
            FormSections(section, item, issues, host, { nv -> set(JsonArray(items.toMutableList().also { it[i] = nv })) }, onPage, "$prefix$key/$i")
        }
    }
    Pill("+ " + s.t("ui-ed-add-item"), c.flat, c.fg, c.fieldBorder) { set(JsonArray(items + JsonObject(emptyMap()))) }
}

/** Routing rules as rows: what to match, the value, and the action (core's `routing::Rule` JSON). */
@Composable
private fun RulesField(label: String, spec: JsonObject, value: JsonElement?, set: (JsonElement?) -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val matchers = spec["matchers"]!!.jsonArray.map { it.jsonObject }
    val actions = spec["actions"]!!.jsonArray.map { it.jsonObject }
    val rules = (value as? JsonArray).orEmpty()
    FieldLabel(label)
    rules.forEachIndexed { i, r ->
        val rule = r.jsonObject
        val m = rule["matchers"]?.jsonArray?.firstOrNull() as? JsonObject
        val mk = m?.keys?.firstOrNull() ?: matchers.first()["value"]!!.jsonPrimitive.content
        val mv = m?.get(mk).str()
        fun put(kind: String = mk, v: String = mv, action: JsonElement = rule["action"] ?: JsonPrimitive("Proxy")) =
            set(JsonArray(rules.toMutableList().also {
                // Limitation: one matcher per rule in this editor; extra matchers of an imported rule are kept after it.
                val rest = rule["matchers"]?.jsonArray?.drop(1).orEmpty()
                it[i] = buildJsonObject { put("matchers", JsonArray(listOf(buildJsonObject { put(kind, JsonPrimitive(v)) }) + rest)); put("action", action) }
            }))
        Column(Modifier.fillMaxWidth().flat(c).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (ch in matchers) Chip(s.t(ch["label"]!!.jsonPrimitive.content), ch["value"]!!.jsonPrimitive.content == mk) { put(kind = ch["value"]!!.jsonPrimitive.content) }
            }
            TextBox(mv, s.t("ui-ed-value"), mono = true) { put(v = it) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (ch in actions) Chip(s.t(ch["label"]!!.jsonPrimitive.content), rule["action"].str() == ch["value"]!!.jsonPrimitive.content) { put(action = ch["value"]!!) }
                Box(Modifier.weight(1f))
                RoundButton(Icon.Trash, s.t("ui-ed-remove", "item" to s.t("ui-ed-rule", "n" to (i + 1).toString())), 48.dp, tint = c.muted, iconSize = 16.dp) { set(JsonArray(rules.filterIndexed { j, _ -> j != i })) }
            }
        }
    }
    Pill("+ " + s.t("ui-ed-add-rule"), c.flat, c.fg, c.fieldBorder) {
        set(JsonArray(rules + buildJsonObject {
            put("matchers", JsonArray(listOf(buildJsonObject { put(matchers.first()["value"]!!.jsonPrimitive.content, JsonPrimitive("")) })))
            put("action", actions.first()["value"]!!)
        }))
    }
}
