package net.foxynet.foxy.vpn

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import net.foxynet.foxy.app.json
import net.foxynet.foxy.logged
import uniffi.foxy.FoxyCore
import java.io.File

/**
 * The bundled geo set (assets/geo): copied into the engines' asset folder as
 * `<sha256>.dat` and registered with core once per app install (they are ~25 MB: never on every start), and the
 * sing-box `.srs` rule sets routing needs are converted from them when geo files arrive.
 */
object Geo {
    private val kinds = listOf("GeoIp" to "geoip.dat", "GeoSite" to "geosite.dat")

    fun ensure(ctx: Context, core: FoxyCore, dir: File) {
        val prefs = ctx.getSharedPreferences("geo", Context.MODE_PRIVATE)
        val stamp = ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        if (prefs.getLong("stamp", 0) == stamp && kinds.all { (k, _) -> prefs.getString(k, null)?.let { File(dir, "$it.dat").isFile } == true }) return
        val ed = prefs.edit()
        for ((kind, name) in kinds) {
            val bytes = runCatching { ctx.assets.open("geo/$name").use { it.readBytes() } }.getOrNull() ?: return // not bundled
            val sha = core.registerGeoDat(kind, bytes)
            File(dir, "$sha.dat").takeIf { !it.isFile }?.writeBytes(bytes)
            ed.putString(kind, sha)
        }
        ed.putLong("stamp", stamp).apply()
    }

    /**
     * Safety net at connect: converts the `.srs` rule sets [targetJson]'s plan still misses (a geo file updated or
     * downloaded after import, an import before the bundled set was registered). They are normally made by [convert]
     * right after the geo files arrive.
     */
    fun prepare(ctx: Context, core: FoxyCore, dir: File, targetJson: String) {
        val prefs = ctx.getSharedPreferences("geo", Context.MODE_PRIVATE)
        val missing = json.parseToJsonElement(core.missingAssets(targetJson)).jsonArray.map { it.jsonObject }
        if (missing.isNotEmpty()) net.foxynet.foxy.Log.i("geo", "at connect: ${missing.size} rule sets still missing")
        convertEach(core, dir, missing, { prefs.getString(it, null) })
    }

    /**
     * Converts the `.srs` rule sets [group]'s servers need (every group when null), once, right after the geo files
     * arrive: what a connect to one server of each protocol would miss (only engines that read `.srs` ask for them;
     * Xray reads the `.dat`). [onProgress] gets (done, total).
     * shortcut: one server per protocol, so a user-group server with its own routing override is left to the
     * at-connect safety net; ask core for the group's tags if that matters.
     */
    fun convert(core: FoxyCore, dir: File, group: Long?, onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        val groups = group?.let { listOf(it) } ?: json.parseToJsonElement(core.groups()).jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.long }
        val needed = groups.flatMap { g ->
            json.parseToJsonElement(core.servers(g)).jsonArray.map { it.jsonObject }
                .filter { it["inert"]?.jsonPrimitive?.booleanOrNull != true }
                .distinctBy { it["protocol"]?.jsonPrimitive?.content }
                .flatMap { srv ->
                    val target = """{"Server":${srv["id"]!!.jsonPrimitive.long}}"""
                    runCatching { json.parseToJsonElement(core.missingAssets(target)).jsonArray.map { it.jsonObject } }.getOrDefault(emptyList())
                }
        }.distinct()
        convertEach(core, dir, needed, { null }, onProgress)
    }

    /** [bundled]: the bundled `.dat`'s sha256 by kind, for an entry without its `source`. */
    private fun convertEach(core: FoxyCore, dir: File, missing: List<JsonObject>, bundled: (String) -> String?, onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        val srs = missing.filter { it["format"]!!.jsonPrimitive.content == "Srs" } // a missing .dat tag can't be made here
        val dats = mutableMapOf<String, ByteArray>()
        srs.forEachIndexed { i, m ->
            onProgress(i, srs.size)
            val kind = m["kind"]!!.jsonPrimitive.content
            // the .dat the plan uses (a provider's or the bundled one); core matches the .srs to it by sha256
            val sha = m["source"]?.jsonPrimitive?.contentOrNull ?: bundled(kind) ?: return@forEachIndexed
            val dat = dats.getOrPut(sha) { File(dir, "$sha.dat").takeIf { it.isFile }?.readBytes() ?: return@forEachIndexed }
            val tag = m["tag"]!!.jsonPrimitive.content
            val out = runCatching { core.registerSrs(dat, kind, tag) }.logged("geo", "rule set $kind").getOrNull() ?: return@forEachIndexed
            File(dir, "${sha256(out)}.srs").writeBytes(out)
            net.foxynet.foxy.Log.i("geo", "rule set $kind:$tag converted (${out.size} bytes)")
        }
        onProgress(srs.size, srs.size)
    }

    /** Deletes the asset files core no longer uses (a removed subscription's geo files, replaced updates). */
    fun prune(core: FoxyCore, dir: File) = core.pruneAssets().forEach { File(dir, it).delete() }

    private fun sha256(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
