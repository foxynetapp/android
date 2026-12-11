package net.foxynet.foxy.app

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** core's `model::Display`: what a provider row shows besides its name (empty for user servers). */
@Serializable
data class Display(
    val description: String? = null,
    val tags: List<String> = emptyList(),
    @SerialName("entry_country") val entryCountry: String? = null,
    val city: String? = null,
    @SerialName("traffic_multiplier") val multiplier: Double? = null,
    /** `Normal`, `Recommended`, `Deprecated`, `Maintenance`, `New`. */
    val status: String = "Normal",
    /** Server load, 0-100, from the last refresh; null = the provider sends none (nothing shown). */
    @SerialName("load_percent") val load: Int? = null,
    @SerialName("status_message") val statusMessage: String? = null,
    val unusable: String? = null,
)

/** USUB `Announcement`; `buttons` are (label, https URL). */
data class Announcement(val id: String, val level: String, val title: String, val text: String, val buttons: List<Pair<String, String>>)

/** What the screens show of one USUB subscription (core's `Subscription`, tokens already blanked by core). */
data class UsubView(
    val host: String,
    val login: Boolean,
    val loggedOut: Boolean,
    /** Fingerprints: the pinned keys, and the keys a body arrived with that don't match them (§8.2). */
    val pinned: List<String>,
    val pending: List<String>,
    /** The URL before a signed move, while it can still be undone (30 days). */
    val movedFrom: String?,
    val label: String?,
    val plan: String?,
    /** `Active`, `Expired`, `Limited`, `Disabled`. */
    val state: String,
    val stateMessage: String?,
    val devicesUsed: Int?,
    /** 0 = unlimited. */
    val devicesAllowed: Int?,
    val renewUrl: String?,
    val panelUrl: String?,
    val supportUrl: String?,
    val usedBytes: Long?,
    val totalBytes: Long?,
    val expire: Long?,
    val announcement: Announcement?,
    /** What the provider's last answer meant (USUB §6.9), when the user should see it. */
    val status: ProviderStatus? = null,
    /** The provider's logo for the light and the dark theme (USUB §4.9): PNG, SVG or ICO bytes, checked by core. */
    val logo: ByteArray? = null,
    val logoDark: ByteArray? = null,
) {
    val hasAccount: Boolean get() = plan != null || label != null || devicesUsed != null || renewUrl != null || panelUrl != null || state != "Active"
}

data class ProviderStatus(val answer: String, val title: String?, val detail: String?, val url: String?, val stopped: Boolean)

object Usub {
    const val CLIENT_ID = "net.foxynet.foxy"
    const val REDIRECT = "net.foxynet.foxy:/oauth/callback"
    const val WAIT_MS = 10 * 60_000L
    private const val WELL_KNOWN = "/.well-known/oauth-authorization-server"
    private const val UNDO_SECS = 30 * 86_400L

    /** The host of an https URL (no userinfo, port or path), for "From host" lines. */
    fun host(url: String): String = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringAfterLast('@').let {
        if (it.startsWith('[')) it.substringBefore(']') + "]" else it.substringBefore(':')
    }

    /** A link opens only when it is https (provider data, a trust boundary). */
    fun safeLink(url: String?): String? = url?.takeIf { it.startsWith("https://") && it.none(Char::isWhitespace) }

    /** Text that leads to the login step: a `usub://login` link or a login URL. */
    fun isLogin(text: String, deepLink: JsonObject?): Boolean =
        deepLink?.get("login")?.jsonPrimitive?.booleanOrNull == true || (text.startsWith("https://") && WELL_KNOWN in text)

    /** A bare provider address (`example.com`, `vpn.example.com:8443`): offered as a login when nothing else reads it. */
    fun looksLikeHost(text: String): Boolean = Regex("^[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+(:\\d{1,5})?$").matches(text) && text.any(Char::isLetter)

    private fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
    private fun num(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.longOrNull

    fun announcement(e: JsonElement?): Announcement? {
        val a = e as? JsonObject ?: return null
        val buttons = (a["buttons"] as? JsonArray).orEmpty().mapNotNull { b ->
            val p = b as? JsonArray ?: return@mapNotNull null
            val label = (p.getOrNull(0) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            safeLink((p.getOrNull(1) as? JsonPrimitive)?.contentOrNull)?.let { label to it }
        }
        return Announcement(str(a, "id").orEmpty(), str(a, "level") ?: "Info", str(a, "title").orEmpty(), str(a, "text").orEmpty(), buttons)
    }

    /** `Subscription.http` as a notice: `answer` picks the strings (`usub-answer-<answer>`). */
    fun status(sub: JsonObject): ProviderStatus? {
        val http = sub["http"] as? JsonObject ?: return null
        val answer = when (str(http, "answer")) {
            "Expired" -> "expired"
            "Disabled" -> "disabled"
            "NotFound" -> "not-found"
            "Gone" -> "gone"
            "Maintenance" -> "maintenance"
            else -> return null // RateLimited isn't the user's problem; Unreachable shows as the refresh error
        }
        val p = http["problem"] as? JsonObject
        return ProviderStatus(answer, str(p, "title")?.takeIf { it.isNotBlank() }, str(p, "detail")?.takeIf { it.isNotBlank() },
            safeLink(str(p, "url")), http["stopped"]?.jsonPrimitive?.booleanOrNull == true)
    }

    /** core's `logo()` answer (`{mime, bytes}` or null) as bytes. */
    fun logo(e: JsonElement?): ByteArray? {
        val o = e as? JsonObject ?: return null
        val bytes = o["bytes"] as? JsonArray ?: return null
        return ByteArray(bytes.size) { (bytes[it] as JsonPrimitive).int.toByte() }
    }

    /**
     * The view of a subscription group's `Subscription` object; `null` for a legacy subscription (no USUB state
     * and no login) unless the provider's status needs showing. [fp] turns a key into its fingerprint (core's);
     * [shown] is core's `announcement()` answer; [logos] core's `logo()` for light and dark.
     */
    fun view(sub: JsonObject, now: Long, fp: (String) -> String, shown: JsonElement?, logos: Pair<ByteArray?, ByteArray?> = null to null): UsubView? {
        val usub = sub["usub"] as? JsonObject
        val login = sub["login"] as? JsonObject
        val status = status(sub)
        if (usub == null && login == null && status == null) return null
        val meta = sub["meta"] as? JsonObject
        fun keys(k: String) = (usub?.get(k) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(fp) }
        val moved = (usub?.get("moved_from") as? JsonArray)?.takeIf { it.size == 2 }?.let { m ->
            val at = (m[1] as? JsonPrimitive)?.longOrNull ?: return@let null
            (m[0] as? JsonPrimitive)?.contentOrNull?.takeIf { now - at < UNDO_SECS }
        }
        val total = num(meta, "total")?.takeIf { it > 0 }
        val used = listOfNotNull(num(meta, "upload"), num(meta, "download")).takeIf { it.isNotEmpty() }?.sum()
        return UsubView(
            host = host(str(sub, "url").orEmpty()),
            login = login != null,
            loggedOut = login?.get("logged_out")?.jsonPrimitive?.booleanOrNull == true,
            pinned = keys("pinned_keys"),
            pending = keys("pending_keys"),
            movedFrom = moved,
            label = str(meta, "label"),
            plan = str(meta, "plan"),
            state = str(meta, "state") ?: "Active",
            stateMessage = str(meta, "state_message"),
            devicesUsed = num(meta, "connected_devices")?.toInt(),
            devicesAllowed = num(meta, "allowed_devices")?.toInt(),
            renewUrl = safeLink(str(meta, "renew_url")),
            panelUrl = safeLink(str(meta, "web_page_url") ?: str(meta, "website_url")),
            supportUrl = safeLink(str(meta, "support_url")),
            usedBytes = used,
            totalBytes = total,
            expire = num(meta, "expire")?.takeIf { it > 0 },
            announcement = announcement(shown),
            status = status,
            logo = logos.first,
            logoDark = logos.second,
        )
    }

    /** Members of a balancer row (`data` is `[version, "<json>"]`), else null. */
    fun members(server: Server): Int? {
        if (server.protocol != "balancer") return null
        val doc = ((server.data as? JsonArray)?.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return null
        return (runCatching { json.parseToJsonElement(doc) }.getOrNull() as? JsonObject)?.get("member_ids")?.let { (it as? JsonArray)?.size }
    }
}
