package net.foxynet.foxy.ui

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Icon as AIcon
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.foxynet.foxy.R
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.vpn.FoxyTileService

/** Per-app routing: Android-side settings, applied to VpnService.Builder at connect. */
object PerApp {
    enum class Mode { Off, Only, Bypass }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("per_app", Context.MODE_PRIVATE)

    fun mode(ctx: Context): Mode = runCatching { Mode.valueOf(prefs(ctx).getString("mode", "Off")!!) }.getOrDefault(Mode.Off)
    fun apps(ctx: Context): Set<String> = prefs(ctx).getStringSet("apps", emptySet()).orEmpty()
    fun save(ctx: Context, mode: Mode, apps: Set<String>) = prefs(ctx).edit().putString("mode", mode.name).putStringSet("apps", apps).apply()

    /**
     * Applies the choice to a VPN builder. Foxy itself always stays INSIDE its VPN: sing-box's TUN stack answers
     * TCP from the TUN address in this process, which breaks when the process is excluded; the
     * engines' own sockets are kept out by VpnService.protect instead.
     */
    fun apply(ctx: Context, b: android.net.VpnService.Builder) {
        val apps = apps(ctx) - ctx.packageName
        when (if (apps.isEmpty()) Mode.Off else mode(ctx)) {
            Mode.Only -> (apps + ctx.packageName).forEach { runCatching { b.addAllowedApplication(it) } } // uninstalled ones are skipped
            Mode.Bypass -> apps.forEach { runCatching { b.addDisallowedApplication(it) } }
            Mode.Off -> {}
        }
    }
}

/** What always-on / lockdown the service last saw (only readable while it runs, API 29+). */
object AlwaysOn {
    fun state(ctx: Context): String? = ctx.getSharedPreferences("always_on", Context.MODE_PRIVATE).getString("state", null)
    fun remember(ctx: Context, alwaysOn: Boolean, lockdown: Boolean) =
        ctx.getSharedPreferences("always_on", Context.MODE_PRIVATE).edit().putString("state", if (lockdown) "lockdown" else if (alwaysOn) "on" else "off").apply()
}

/** The Android rows at the end of Settings: per-app routing, always-on and kill switch, the tile. */
@Composable
fun AndroidRows(openPerApp: () -> Unit, openNotices: () -> Unit) {
    val c = Foxy.colors
    val ctx = LocalContext.current
    val mode = PerApp.mode(ctx)
    val n = PerApp.apps(ctx).size
    Column(Modifier.padding(top = 14.dp)) {
        FText(stringResource(R.string.android_section).uppercase(), 11.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.6.sp)
        DrillRow(stringResource(R.string.per_app), when {
            mode == PerApp.Mode.Off || n == 0 -> stringResource(R.string.per_app_off)
            mode == PerApp.Mode.Only -> stringResource(R.string.per_app_sum_only, n)
            else -> stringResource(R.string.per_app_sum_bypass, n)
        }, onClick = openPerApp)
        DrillRow(stringResource(R.string.always_on), stringResource(when (AlwaysOn.state(ctx)) {
            "lockdown" -> R.string.always_on_lockdown; "on" -> R.string.always_on_on; "off" -> R.string.always_on_off; else -> R.string.always_on_unknown
        })) { ctx.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
        FText(stringResource(R.string.always_on_hint), 11.sp, color = c.muted, lineHeight = 15.sp, modifier = Modifier.padding(top = 4.dp))
        var added by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            FText(stringResource(R.string.tile_add), 14.sp, FontWeight.Medium, modifier = Modifier.weight(1f))
            if (Build.VERSION.SDK_INT >= 33) {
                if (added) FText(stringResource(R.string.tile_added), 12.sp, color = c.ok)
                else TextLink(stringResource(R.string.tile_add_action)) {
                    ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
                        ComponentName(ctx, FoxyTileService::class.java), ctx.getString(R.string.tile_label),
                        AIcon.createWithResource(ctx, R.drawable.ic_tile), ctx.mainExecutor,
                    ) { added = it == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED || it == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED }
                }
            }
        }
        if (Build.VERSION.SDK_INT < 33) FText(stringResource(R.string.tile_manual), 11.sp, color = c.muted)
        val widgets = ctx.getSystemService(android.appwidget.AppWidgetManager::class.java)
        if (widgets?.isRequestPinAppWidgetSupported == true) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            FText(stringResource(R.string.widget_add), 14.sp, FontWeight.Medium, modifier = Modifier.weight(1f))
            TextLink(stringResource(R.string.tile_add_action)) { widgets.requestPinAppWidget(ComponentName(ctx, net.foxynet.foxy.vpn.FoxyWidget::class.java), null, null) }
        }
        // About: version, source (GPLv3), offline third-party notices
        val s = LocalStrings.current
        FText(s.t("ui-set-about").uppercase(), 11.sp, FontWeight.SemiBold, color = c.muted, letterSpacing = 0.6.sp, modifier = Modifier.padding(top = 16.dp))
        DrillRow(s.t("ui-set-version"), net.foxynet.foxy.BuildConfig.VERSION_NAME) {}
        DrillRow(s.t("ui-set-source"), "github.com/foxynetapp") {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/foxynetapp")))
        }
        DrillRow(s.t("ui-set-notices"), "GPL-3.0", onClick = openNotices)
    }
}

private class AppRow(val pkg: String, val label: String, val system: Boolean, val icon: ImageBitmap?)

/** The per-app routing page: mode, search, system apps, checklist. */
@Composable
fun PerAppPage(onClose: () -> Unit) {
    val c = Foxy.colors
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(PerApp.mode(ctx)) }
    var picked by remember { mutableStateOf(PerApp.apps(ctx)) }
    var query by remember { mutableStateOf("") }
    var system by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppRow>?>(null) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.getInstalledApplications(0).filter { it.packageName != ctx.packageName }.map {
                AppRow(it.packageName, pm.getApplicationLabel(it).toString(), it.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    runCatching { pm.getApplicationIcon(it).toBitmap(64, 64).asImageBitmap() }.getOrNull())
            }
        }
    }
    fun save(m: PerApp.Mode = mode, p: Set<String> = picked) { mode = m; picked = p; PerApp.save(ctx, m, p) }
    SheetFrame(stringResource(R.string.per_app), onClose, fixedHeight = 740.dp) {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Segmented(listOf(
                PerApp.Mode.Off.name to stringResource(R.string.per_app_off),
                PerApp.Mode.Only.name to stringResource(R.string.per_app_only),
                PerApp.Mode.Bypass.name to stringResource(R.string.per_app_bypass),
            ), mode.name) { save(m = PerApp.Mode.valueOf(it)) }
            if (mode == PerApp.Mode.Only && picked.isEmpty()) FText(stringResource(R.string.per_app_none_only), 12.sp, color = c.warn)
            TextBox(query, stringResource(R.string.per_app_search), placeholder = stringResource(R.string.per_app_search)) { query = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chip(stringResource(R.string.per_app_system), system, multi = true) { system = !system }
                Box(Modifier.weight(1f))
                val all = apps?.count { system || !it.system } ?: 0
                FText(stringResource(R.string.per_app_count, picked.size, all), 12.sp, color = c.muted, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        val list = apps.orEmpty().filter { (system || !it.system || it.pkg in picked) && (query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true)) }
            .sortedWith(compareBy<AppRow>({ it.pkg !in picked }, { it.label.lowercase() }))
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            items(list, key = { it.pkg }) { a ->
                val on = a.pkg in picked
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .toggleable(on, role = Role.Checkbox) { save(p = if (on) picked - a.pkg else picked + a.pkg) }.padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (a.icon != null) Image(a.icon, null, Modifier.size(32.dp)) else Box(Modifier.size(32.dp))
                    Column(Modifier.weight(1f)) {
                        FText(a.label, 14.sp, FontWeight.Medium, maxLines = 1)
                        // package names read left to right in RTL too
                        androidx.compose.runtime.CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            FText(a.pkg, 11.sp, color = c.muted, mono = true, maxLines = 1)
                        }
                    }
                    Checkbox(on, null, colors = CheckboxDefaults.colors(checkedColor = c.ok, checkmarkColor = c.bg, uncheckedColor = c.muted))
                }
            }
        }
        FText(stringResource(R.string.per_app_self) + "  " + stringResource(R.string.per_app_reconnect), 11.sp, color = c.muted, modifier = Modifier.padding(20.dp))
    }
}
