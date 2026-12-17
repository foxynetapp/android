package net.foxynet.foxy

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException

/**
 * The app's one log, from process start: every line any part of the app writes. Kotlin through this object; the
 * engines' (Go), core's (Rust) and native code's stdout/stderr through a pipe; this process's logcat (strongSwan, the
 * framework); a Go crash and the previous process's exit reason at the next start. One line each:
 * `<UTC stamp> <LEVEL> [<source>] <text>`. It stays on the device until the user exports it (no telemetry).
 * Debug builds mirror it to logcat under the tag `Foxy`.
 */
object Log {
    // current + previous at 4 MB each: hours of debug-level engine output, still small enough to send by mail
    private const val MAX = 4L shl 20
    private const val MIRROR = "Foxy"
    private val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    private var dir: File? = null
    private var out: FileOutputStream? = null
    private var size = 0L
    /** Rotations in this process, so a reader knows its file became the previous one. */
    @Volatile var rotations = 0
        private set

    /** Oldest first: the previous file, then the current one. */
    fun files(): List<File> = dir?.let { listOf(File(it, "foxy.log.1"), File(it, "foxy.log")) }.orEmpty()

    /** Where Go writes a fatal crash (it can't reach the pipe in time); read back at the next start. */
    fun goCrashFile(): File? = dir?.let { File(it, "go-crash.txt") }

    fun start(app: Context) {
        val d = File(app.filesDir, "logs").also { it.mkdirs() }
        File(app.filesDir, "engines.log").delete() // the old per-session log
        synchronized(this) {
            dir = d
            size = File(d, "foxy.log").length()
            out = FileOutputStream(File(d, "foxy.log"), true)
        }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> e("crash", "uncaught on thread ${t.name}", e); prev?.uncaughtException(t, e) }
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        i("app", "process start: ${info.versionName} (${info.longVersionCode}), Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        goCrashFile()?.takeIf { it.length() > 0 }?.let { f -> f.forEachLine { e("engine-crash", it) }; f.delete() }
        if (Build.VERSION.SDK_INT >= 30) exits(app)
        runCatching { stdio() }.logged("log", "capturing stdout/stderr")
        runCatching { logcat() }.logged("log", "reading logcat")
    }

    fun d(tag: String, msg: String, t: Throwable? = null) = write(android.util.Log.DEBUG, "DEBUG", tag, msg, t)
    fun i(tag: String, msg: String, t: Throwable? = null) = write(android.util.Log.INFO, "INFO", tag, msg, t)
    fun w(tag: String, msg: String, t: Throwable? = null) = write(android.util.Log.WARN, "WARN", tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = write(android.util.Log.ERROR, "ERROR", tag, msg, t)

    // mirrored only in debug builds: logcat is readable over adb and the file isn't redacted (subscription URLs)
    private fun write(priority: Int, level: String, tag: String, msg: String, t: Throwable?, mirror: Boolean = BuildConfig.DEBUG) {
        val text = if (t == null) msg else msg + "\n" + t.stackTraceToString()
        if (mirror) android.util.Log.println(priority, MIRROR, "[$tag] $text")
        val head = stamp.format(Instant.now()) + " " + level.padEnd(5) + " [" + tag + "] "
        val bytes = text.trimEnd().lines().joinToString("") { head + it + "\n" }.toByteArray()
        synchronized(this) {
            val o = out ?: return
            try {
                o.write(bytes)
                size += bytes.size
                if (size > MAX) rotate()
            } catch (e: Exception) {
                android.util.Log.e(MIRROR, "log write failed", e)
            }
        }
    }

    private fun rotate() {
        val d = dir ?: return
        out?.close()
        File(d, "foxy.log").renameTo(File(d, "foxy.log.1"))
        out = FileOutputStream(File(d, "foxy.log"), true)
        size = 0
        rotations++
    }

    /**
     * Clear in the log viewer: both files emptied (export and a reopened viewer start here), counted as a rotation so
     * an open reader starts over. The new file is opened first: if that fails, logging goes on as before.
     */
    fun clear() {
        synchronized(this) {
            val d = dir ?: return
            val fresh = FileOutputStream(File(d, "foxy.log"), false)
            runCatching { out?.close() }
            out = fresh
            size = 0
            rotations++
            val prev = File(d, "foxy.log.1")
            if (!prev.delete() && prev.exists()) throw java.io.IOException("couldn't delete ${prev.name}")
        }
        i("log", "log cleared by the user")
    }

    /** Both files as one text, oldest first; taken under the write lock so a rotation can't split it. */
    @Synchronized fun text(): String = files().filter { it.exists() }.joinToString("") { it.readText() }

    /**
     * fds 1 and 2 into a pipe read here: Go (Xray, sing-box, amneziawg, panics, goroutine dumps), Rust and C write
     * there, and Android points them at /dev/null. A writer waits while this reader is behind, so it never stops.
     */
    private fun stdio() {
        val (r, w) = ParcelFileDescriptor.createPipe()
        Os.dup2(w.fileDescriptor, 1)
        Os.dup2(w.fileDescriptor, 2)
        w.close()
        reader("stdio") { ParcelFileDescriptor.AutoCloseInputStream(r).bufferedReader() }
    }

    /** This process's own logcat (strongSwan's charon, the framework, libraries), minus our own mirror. */
    private fun logcat() {
        val p = ProcessBuilder("logcat", "-v", "tag", "--pid=${android.os.Process.myPid()}", "$MIRROR:S", "*:V").redirectErrorStream(true).start()
        reader("logcat") { p.inputStream.bufferedReader() }
    }

    private fun reader(name: String, open: () -> BufferedReader) = Thread({
        try {
            open().useLines { lines ->
                for (l in lines) {
                    // a bad line must not end the reader: the engines' writes would then block on a full pipe
                    if (name == "stdio") write(0, runCatching { uniffi.foxy.logLevel(l).uppercase() }.getOrDefault("").ifEmpty { "INFO" }, "engine", l, null, mirror = false)
                    // `-v tag`: "W/tag: text"
                    else write(0, when (l.firstOrNull()) { 'V', 'D' -> "DEBUG"; 'W' -> "WARN"; 'E', 'F', 'A' -> "ERROR"; else -> "INFO" }, "logcat", l.substringAfter('/'), null, mirror = false)
                }
            }
            w("log", "$name reader ended")
        } catch (t: Throwable) {
            e("log", "$name reader failed", t)
        }
    }, "log-$name").apply { isDaemon = true; start() }

    /** Why earlier processes ended (a native crash, an ANR, the system killing it): Android keeps the last few. */
    @androidx.annotation.RequiresApi(30)
    private fun exits(app: Context) {
        val prefs = app.getSharedPreferences("log", Context.MODE_PRIVATE)
        val seen = prefs.getLong("exit_seen", 0)
        val all = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).filter { it.timestamp > seen }
        val names = listOf("unknown", "exit self", "signaled", "low memory", "crash", "native crash", "ANR", "initialization failure",
            "permission change", "excessive resource usage", "user requested", "user stopped", "dependency died", "other", "freezer",
            "package state change", "package updated")
        for (x in all.reversed()) {
            val msg = "an earlier process ended at ${stamp.format(Instant.ofEpochMilli(x.timestamp))}: ${names.getOrElse(x.reason) { "reason ${x.reason}" }}, status ${x.status}, ${x.description.orEmpty()}"
            if (x.reason in 4..6) e("app", msg) else i("app", msg)
        }
        all.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong("exit_seen", it).apply() }
    }
}

/** A swallowed failure still lands in the log (cancellation is not a failure). */
fun <T> Result<T>.logged(tag: String, what: String): Result<T> =
    onFailure { if (it !is CancellationException) Log.w(tag, "$what: $it") }
