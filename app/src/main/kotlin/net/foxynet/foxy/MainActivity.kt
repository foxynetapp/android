package net.foxynet.foxy

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import net.foxynet.foxy.ui.FoxyRoot

class MainActivity : ComponentActivity() {
    /** Text shared to Foxy (a link or config text): opens the Add flow with it, never imports silently. */
    private val shared = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent) // a recreated activity mustn't replay a link or callback
        setContent { FoxyRoot(application as FoxyApp, shared) }
    }

    override fun onStart() {
        super.onStart()
        (application as FoxyApp).store.runDue() // foreground: refresh what is due (no background jobs)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { shared.value = it }
        if (i?.action == Intent.ACTION_VIEW) {
            val uri = i.data ?: return
            when (uri.scheme?.lowercase()) {
                "net.foxynet.foxy" -> (application as FoxyApp).store.login.callback(uri.toString())
                "usub" -> shared.value = uri.toString()
                // another device's receive QR from a stock camera: Add opens Send to a device
                "foxy" -> if (uri.host == "receive") shared.value = uri.toString()
            }
        }
    }
}
