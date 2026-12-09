package net.foxynet.foxy.vpn

import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.foxynet.foxy.FoxyApp
import net.foxynet.foxy.MainActivity
import net.foxynet.foxy.R
import net.foxynet.foxy.app.Conn

/** The Quick Settings tile: tap toggles; consent missing or no servers opens the app. */
class FoxyTileService : TileService() {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var watch: Job? = null
    private val store get() = (application as FoxyApp).store

    override fun onStartListening() {
        watch = scope.launch { store.state.collect { render() } }
    }

    override fun onStopListening() {
        watch?.cancel()
    }

    private fun render() {
        val t = qsTile ?: return
        val st = store.state.value
        val conn = st.session.conn
        t.label = getString(R.string.tile_label)
        t.state = when (conn) { is Conn.Connected, is Conn.Connecting -> Tile.STATE_ACTIVE; else -> Tile.STATE_INACTIVE }
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = when {
            st.selected == null -> getString(R.string.tile_no_server)
            conn is Conn.Connecting -> getString(R.string.tile_connecting)
            conn is Conn.Error -> getString(R.string.tile_failed)
            else -> st.selected.name
        }
        if (Build.VERSION.SDK_INT >= 30) t.stateDescription = t.subtitle
        t.updateTile()
    }

    override fun onClick() {
        val st = store.state.value
        when (st.session.conn) {
            is Conn.Connected, is Conn.Connecting -> FoxyVpnService.disconnect(this)
            else -> {
                val sel = st.selected
                if (sel == null || VpnService.prepare(this) != null) openApp() // the app asks for consent / a server
                else FoxyVpnService.connect(this, """{"Server":${sel.id}}""")
            }
        }
    }

    private fun openApp() {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}
