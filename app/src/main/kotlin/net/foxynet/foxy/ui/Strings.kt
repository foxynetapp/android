package net.foxynet.foxy.ui

import uniffi.foxy.catalog
import uniffi.foxy.isRtl
import uniffi.foxy.localizeDigits
import uniffi.foxy.shortDate

/**
 * Screen text from core's Fluent catalogs, for one locale with English underneath.
 */
class Strings(val locale: String, private val map: Map<String, String>) {
    /** The text of [id]; the id itself when unknown (visible, so it gets fixed). */
    fun t(id: String): String = map[id] ?: id

    /** [t] with plural selects chosen and `{ $name }` placeables filled. */
    fun t(id: String, vararg args: Pair<String, String>): String =
        args.fold(select(locale, t(id), args.toList())) { s, (k, v) -> s.replace("{ \$$k }", v) }

    val rtl: Boolean get() = isRtl(locale)

    fun date(unixSecs: Long): String = shortDate(locale, unixSecs)

    /** Numbers in the locale's digits. */
    fun num(text: String): String = localizeDigits(locale, text)

    /** Localised country name for an ISO code (or `LAN`); the upper-case code when the catalog has none. */
    fun country(code: String): String = map["ui-country-${code.lowercase()}"] ?: code.uppercase()

    companion object {
        fun load(locale: String): Strings {
            val en = catalog("en").orEmpty()
            val loc = if (catalog(locale) != null) locale else "en"
            val map = LinkedHashMap<String, String>()
            lines(en).forEach { (k, v) -> map[k] = v }
            if (loc != "en") lines(catalog(loc).orEmpty()).forEach { (k, v) -> map[k] = v }
            return Strings(loc, map)
        }

        /**
         * `id = value` messages and their attributes (`    .x = …` under `id` becomes `id.x`). A value with an
         * open `{` (a select) goes on over the indented lines that follow.
         */
        internal fun lines(catalog: String): List<Pair<String, String>> {
            fun depth(s: String) = s.count { it == '{' } - s.count { it == '}' }
            val out = mutableListOf<Pair<String, String>>()
            var last = ""
            for (l in catalog.lines()) {
                val prev = out.lastOrNull()
                if (prev != null && depth(prev.second) > 0) {
                    out[out.size - 1] = prev.first to (prev.second + "\n" + l.trim())
                    continue
                }
                if (l.startsWith('#') || l.startsWith('-')) continue
                val i = l.indexOf(" = ")
                if (i < 0) continue
                val k = l.substring(0, i).trim()
                val v = l.substring(i + 3).trim()
                if (l.startsWith(' ')) {
                    if (k.startsWith('.') && last.isNotEmpty()) out += "$last${k}" to v
                    continue
                }
                last = k
                out += k to v
            }
            return out
        }

        private fun asciiDigits(n: String) = n.trim().map { c ->
            when (c) {
                in '۰'..'۹' -> '0' + (c - '۰')
                in '٠'..'٩' -> '0' + (c - '٠')
                else -> c
            }
        }.joinToString("")

        /** CLDR plural category ("one" / "other"; en: exactly "1", fa: i = 0 or n = 1). */
        internal fun plural(locale: String, n: String): String {
            val ascii = asciiDigits(n)
            val v = ascii.toDoubleOrNull()
            return when {
                ascii == "1" -> "one"
                v != null && locale == "fa" && (v == 1.0 || (v >= 0.0 && v < 1.0)) -> "one"
                else -> "other"
            }
        }

        /**
         * Fluent selects `{ $n -> [one] … *[other] … }` resolved against [args] (exact `[1]` keys first, then
         * the plural category, then the `*` default).
         * Limitation: one variant per line and no nested selects; move to a Fluent
         * library if the catalogs ever need more.
         */
        internal fun select(locale: String, text: String, args: List<Pair<String, String>>): String {
            val out = StringBuilder()
            var rest = text
            while (true) {
                val arrow = rest.indexOf("->")
                if (arrow < 0) break
                val start = rest.lastIndexOf('{', arrow)
                if (start < 0) break
                out.append(rest, 0, start)
                val body = rest.substring(start + 1)
                val a = body.indexOf("->")
                val head = body.substring(0, a)
                val variants = body.substring(a + 2)
                val name = head.trim().removePrefix("$")
                var d = 0
                var end = variants.length
                for ((i, c) in variants.withIndex()) {
                    if (c == '{') d++
                    else if (c == '}') { if (d == 0) { end = i; break } else d-- }
                }
                val value = args.firstOrNull { it.first == name }?.second.orEmpty()
                val cat = plural(locale, value)
                var exact: String? = null
                var byCat: String? = null
                var def: String? = null
                for (line in variants.substring(0, end).lines().map { it.trim() }.filter { '[' in it }) {
                    val isDefault = line.startsWith('*')
                    val v = line.trimStart('*')
                    if (!v.startsWith('[')) continue
                    val close = v.indexOf(']')
                    if (close < 0) continue
                    val key = v.substring(1, close)
                    val t = v.substring(close + 1).trim()
                    if (key == asciiDigits(value)) exact = t else if (key == cat) byCat = byCat ?: t
                    if (isDefault) def = t
                }
                out.append(exact ?: byCat ?: def ?: "")
                rest = if (end + 1 <= variants.length) variants.substring(minOf(end + 1, variants.length)) else ""
            }
            out.append(rest)
            return out.toString()
        }
    }
}
