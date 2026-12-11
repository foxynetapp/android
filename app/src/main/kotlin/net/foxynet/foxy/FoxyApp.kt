package net.foxynet.foxy

import android.app.Application
import android.os.StrictMode
import uniffi.foxy.EventListener
import uniffi.foxy.FoxyCore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Owns the one `FoxyCore` of the process (UI and VpnService share it, so only one process opens foxy.db). */
class FoxyApp : Application() {
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 64)
    /** Core's `Event`s as JSON (emitted on core's thread, maybe inside a core call: never call core from the listener): invalidations, re-read what you show. */
    val events: SharedFlow<String> = _events

    /** Opened lazily off the main thread (it does disk I/O). */
    val core: FoxyCore by lazy {
        FoxyCore.open(filesDir.path, CAPS, object : EventListener {
            override fun onEvent(eventJson: String) { Log.d("core", "event $eventJson"); _events.tryEmit(eventJson) }
        })
    }

    /** The screens' state and commands (application layer). */
    val store: net.foxynet.foxy.app.AppStore by lazy { net.foxynet.foxy.app.AppStore(this) }

    override fun onCreate() {
        super.onCreate()
        Log.start(this)
        net.foxynet.foxy.engine.Engines.crashFile = Log.goCrashFile()?.path
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectAll().penaltyLog().build())
        }
    }

    companion object {
        /** `PlatformCaps`: what this shell implements. Each engine and feature is added when it lands (phase 2+). */
        const val CAPS = """{"engines":["Xray","SingBox","WireGuardNt","AmneziaWg","SystemVpn"],"traffic_modes":["Tun","LocalProxy"],"latency":[],"per_app_routing":false,"kill_switch":false}"""
    }
}
