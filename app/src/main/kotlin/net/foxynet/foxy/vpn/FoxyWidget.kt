package net.foxynet.foxy.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.view.View
import android.widget.RemoteViews
import net.foxynet.foxy.FoxyApp
import net.foxynet.foxy.MainActivity
import net.foxynet.foxy.R
import net.foxynet.foxy.app.Conn

/**
 * The 1x1 home-screen widget: the power button and its state (Connect, Connecting… with a spinning
 * ring, Connected over the exit country's faded flag). RemoteViews, no periodic updates: the service
 * and the store push [refresh] when the state changes, nothing else.
 */
class FoxyWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = refresh(ctx)

    /** The tile's tap. Not exported (the widget provider must be), so only the widget's PendingIntent reaches it. */
    class Toggle : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val st = (ctx.applicationContext as FoxyApp).store.state.value
            when (st.session.conn) {
                is Conn.Connected, is Conn.Connecting -> FoxyVpnService.disconnect(ctx)
                else -> {
                    val sel = st.selected
                    // consent missing or no server: the app asks (a broadcast can't show the consent dialog)
                    if (sel == null || VpnService.prepare(ctx) != null) ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    else FoxyVpnService.connect(ctx, """{"Server":${sel.id}}""")
                }
            }
        }
    }

    companion object {

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, FoxyWidget::class.java))
            if (ids.isEmpty()) return
            val st = (ctx.applicationContext as FoxyApp).store.state.value
            val conn = st.session.conn
            val sel = st.selected
            val on = conn is Conn.Connected && sel != null
            val name = sel?.name ?: ctx.getString(R.string.tile_no_server)
            val v = RemoteViews(ctx.packageName, R.layout.widget)
            val busy = conn is Conn.Connecting
            v.setInt(R.id.widget_toggle, "setBackgroundResource", if (on) R.drawable.widget_toggle_on else R.drawable.widget_toggle_off)
            v.setInt(R.id.widget_toggle, "setColorFilter", if (on) 0xFF052E16.toInt() else ctx.getColor(R.color.widget_fg))
            v.setViewVisibility(R.id.widget_spin, if (busy) View.VISIBLE else View.GONE)
            // connected: the exit country's flag fills the tile, faded; the relay's sits in the corner
            val bg = if (on) flag(ctx, sel!!.country.orEmpty()) else null
            v.setViewVisibility(R.id.widget_flag_bg, if (bg != null) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.widget_shade, if (bg != null) View.VISIBLE else View.GONE)
            bg?.let { v.setImageViewBitmap(R.id.widget_flag_bg, it); v.setInt(R.id.widget_flag_bg, "setImageAlpha", 120) }
            val entry = if (on) sel!!.display.entryCountry?.takeIf { it != sel.country }?.let { flag(ctx, it) } else null
            v.setViewVisibility(R.id.widget_entry, if (entry != null) View.VISIBLE else View.GONE)
            entry?.let { v.setImageViewBitmap(R.id.widget_entry, it) }
            v.setTextViewText(R.id.widget_status, ctx.getString(when {
                on -> R.string.notif_connected
                busy -> R.string.tile_connecting
                conn is Conn.Error -> R.string.widget_failed
                else -> R.string.widget_connect
            }))
            val label = when {
                on -> ctx.getString(R.string.notif_disconnect)
                busy -> ctx.getString(R.string.tile_connecting) + ", " + ctx.getString(R.string.notif_disconnect)
                conn is Conn.Error -> ctx.getString(R.string.tile_failed)
                else -> ctx.getString(R.string.tile_label)
            } + ", " + name
            v.setContentDescription(R.id.widget_root, label)
            // one target: the whole 1x1 tile toggles (connect, or disconnect while connected or connecting)
            val toggle = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, Toggle::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.widget_root, toggle)
            mgr.updateAppWidget(ids, v)
        }

        /** The flag from the app's assets (the same files the server list shows), or null for an unknown code. */
        private fun flag(ctx: Context, cc: String): android.graphics.Bitmap? = cc.lowercase().takeIf { it.length == 2 }?.let { c ->
            runCatching { ctx.assets.open("flags/$c.webp").use { android.graphics.BitmapFactory.decodeStream(it) } }.getOrNull()
        }
    }
}
