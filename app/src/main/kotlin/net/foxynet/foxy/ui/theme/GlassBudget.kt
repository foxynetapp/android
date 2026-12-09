package net.foxynet.foxy.ui.theme

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window

/**
 * Solid surfaces on phones too slow for the glass blur. Measured, not guessed from
 * the model: the first [FRAMES] frames drawn with glass; a median over [SLOW_MS] means the render thread can't
 * keep up with the blur (older phones: about 30 ms; recent phones: under 10). Decided once per install.
 */
object GlassBudget {
    private const val FRAMES = 90
    private const val SLOW_MS = 24.0
    private const val KEY = "glass_too_slow"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)

    fun tooSlow(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY, false)

    /** Measures frames until the verdict; [onSlow] runs on the main thread if this phone is too slow. */
    fun watch(activity: Activity, onSlow: () -> Unit): () -> Unit {
        val window = activity.window
        val ms = ArrayList<Double>(FRAMES)
        val main = Handler(Looper.getMainLooper())
        lateinit var listener: Window.OnFrameMetricsAvailableListener
        listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L || ms.size >= FRAMES) return@OnFrameMetricsAvailableListener
            ms += m.getMetric(FrameMetrics.TOTAL_DURATION) / 1e6
            if (ms.size == FRAMES) main.post {
                runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
                if (median(ms) > SLOW_MS) { prefs(activity).edit().putBoolean(KEY, true).apply(); onSlow() }
            }
        }
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        return { runCatching { window.removeOnFrameMetricsAvailableListener(listener) } }
    }

    internal fun median(v: List<Double>): Double = v.sorted().let { it[it.size / 2] }
}
