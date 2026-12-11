package net.foxynet.foxy.vpn

import android.content.Context
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.foxynet.foxy.app.json
import net.foxynet.foxy.logged
import uniffi.foxy.FoxyCore
import java.io.File

/**
 * The bundled geo set (assets/geo): copied into the engines' asset folder as
 * `<sha256>.dat` and registered with core once per app install (they are ~25 MB: never on every start), and the
 * sing-box `.srs` rule sets a plan needs are converted from them on demand.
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

    /** Converts the `.srs` rule sets [targetJson]'s plan is missing from the bundled `.dat`. */
    fun prepare(ctx: Context, core: FoxyCore, dir: File, targetJson: String) {
        val prefs = ctx.getSharedPreferences("geo", Context.MODE_PRIVATE)
        val missing = json.parseToJsonElement(core.missingAssets(targetJson)).jsonArray.map { it.jsonObject }
        val dats = mutableMapOf<String, ByteArray>()
        for (m in missing) {
            if (m["format"]!!.jsonPrimitive.content != "Srs") continue // a missing .dat tag can't be made here
            val kind = m["kind"]!!.jsonPrimitive.content
            // the .dat the plan uses (a provider's or the bundled one); core matches the .srs to it by sha256
            val sha = m["source"]?.jsonPrimitive?.contentOrNull ?: prefs.getString(kind, null) ?: continue
            val dat = dats.getOrPut(sha) { File(dir, "$sha.dat").takeIf { it.isFile }?.readBytes() ?: continue }
            val srs = runCatching { core.registerSrs(dat, kind, m["tag"]!!.jsonPrimitive.content) }.logged("geo", "rule set $kind").getOrNull() ?: continue
            File(dir, "${sha256(srs)}.srs").writeBytes(srs)
        }
    }

    /** Deletes the asset files core no longer uses (a removed subscription's geo files, replaced updates). */
    fun prune(core: FoxyCore, dir: File) = core.pruneAssets().forEach { File(dir, it).delete() }

    private fun sha256(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}
