package net.foxynet.foxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.withContext
import net.foxynet.foxy.ui.theme.Foxy
import net.foxynet.foxy.Log
import uniffi.foxy.redactLog
import java.io.File
import java.io.RandomAccessFile

private data class LogLine(val n: Long, val level: String, val text: String)

private fun rank(level: String) = when (level) { "ERROR" -> 3; "WARN" -> 2; "INFO" -> 1; else -> 0 }

/** The app log from its first line on, then each read what was added since; follows a rotation. */
internal class LogTail(private val files: () -> List<File> = Log::files, private val rotations: () -> Int = { Log.rotations }) {
    private var pos = -1L
    private var seen = 0

    fun read(): List<String> {
        val (prev, cur) = files()
        val out = StringBuilder()
        if (pos < 0) { if (prev.exists()) out.append(prev.readText()); pos = 0; seen = rotations() }
        // rotated: the rest of the file read so far is the previous file now
        // (twice or more since the last read: that file is gone; the previous one is all new)
        rotations().let { r -> if (r != seen) { if (r - seen > 1) pos = 0; seen = r; out.append(from(prev)); pos = 0 } }
        out.append(from(cur))
        return out.lines().filter { it.isNotBlank() }
    }

    /** [f] from [pos] up to its last complete line. */
    private fun from(f: File): String {
        if (!f.exists()) return ""
        return RandomAccessFile(f, "r").use { r ->
            val bytes = ByteArray((r.length() - pos).coerceAtLeast(0).toInt())
            r.seek(pos)
            r.readFully(bytes)
            val end = bytes.lastIndexOf('\n'.code.toByte()) + 1
            pos += end
            bytes.decodeToString(0, end)
        }
    }
}

/**
 * The app log ([Log]): every line since the oldest kept one, live. Each line is redacted by core when shown
 * (UUIDs, keys, passwords, URL userinfo, server hosts).
 */
@Composable
fun LogSheet(hosts: List<String>, onClose: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    val lines = remember { mutableStateListOf<LogLine>() }
    var min by remember { mutableStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf(true) }
    var cleared by remember { mutableStateOf(false) }
    var clearError by remember { mutableStateOf<String?>(null) }
    var clears by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val tail = remember { LogTail() }
    val list = rememberLazyListState()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(paused) {
        // polls only while the log is on screen (the VPN keeps the process alive in the background)
        if (!paused) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { while (true) {
            val at = clears
            val add = withContext(Dispatchers.IO) { tail.read() }
            // read before a Clear finished: those lines are gone
            if (at != clears) continue
            // the level sits right after the 24-character stamp (Log's line format)
            var n = lines.lastOrNull()?.n ?: 0
            if (add.isNotEmpty()) lines.addAll(add.map { LogLine(++n, it.drop(25).take(5).trim(), it) })
            delay(1000)
        } }
    }
    val shown = remember(lines.size, min) { lines.filter { rank(it.level) >= min } }
    LaunchedEffect(shown.size, follow) { if (follow && shown.isNotEmpty()) list.scrollToItem(shown.lastIndex) }
    val sel = rememberSelectionState()
    val selecting = sel.selectedTexts.any { it.isNotEmpty() }
    // selecting turns Auto-scroll off, so the text stays under the finger
    LaunchedEffect(selecting) { if (selecting) follow = false }
    val ctx = LocalContext.current
    SheetFrame(s.t("ui-log-title") + if (paused) " · " + s.t("ui-log-paused") else "", onClose, fixedHeight = 740.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "ui-log-all", 1 to "ui-log-info-up", 2 to "ui-log-warn-up", 3 to "ui-log-errors").forEach { (r, k) -> Chip(s.t(k), min == r) { min = r } }
            }
            RoundButton(Icon.Clear, s.t("ui-log-clear"), 48.dp, tint = c.muted, iconSize = 18.dp) {
                // Clear deletes the log itself, so a reopened sheet and the export start here too
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { Log.clear() } }
                    r.onSuccess { clears++; lines.clear(); cleared = true; clearError = null }
                    r.onFailure { Log.e("log", "clearing the log failed", it); clearError = s.t("ui-log-clear-fail", "error" to it.toString()) }
                }
            }
            RoundButton(if (paused) Icon.Play else Icon.Pause, s.t("ui-log-pause"), 48.dp, tint = if (paused) c.fg else c.muted, iconSize = 18.dp) { paused = !paused }
            RoundButton(Icon.Follow, s.t("ui-log-follow"), 48.dp, tint = if (follow) c.fg else c.muted, iconSize = 18.dp) { follow = !follow }
        }
        // Back clears a selection before it closes the sheet
        BackHandler(selecting) { sel.clear() }
        // log text reads left to right in RTL too
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            // long-press selects; Ctrl+A selects, Ctrl+C copies the selection, or every line shown when nothing is
            // selected. shortcut: a lazy list only selects the lines composed (on screen); Ctrl+C or Export logs copy all
            SelectionContainer(sel, Modifier.weight(1f).onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || !e.isCtrlPressed || e.isAltPressed || e.isShiftPressed) return@onPreviewKeyEvent false
                when {
                    e.key == Key.A -> { sel.selectAll(); true }
                    e.key == Key.C && !selecting -> {
                        ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                            android.content.ClipData.newPlainText("log", shown.joinToString("\n") { redactLog(it.text, hosts) }))
                        Log.i("log", "copied ${shown.size} lines")
                        true
                    }
                    else -> false
                }
            }) {
                LazyColumn(
                    Modifier.fillMaxSize().padding(12.dp).clip(RoundedCornerShape(12.dp)).background(c.field).padding(10.dp).semantics { },
                    state = list,
                ) {
                    clearError?.let { e -> item { FText(e, 12.sp, color = c.err, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) } }
                    if (shown.isEmpty()) item { FText(s.t(if (cleared) "ui-log-cleared" else "ui-log-nothing"), 12.sp, color = c.muted) }
                    items(shown, key = { it.n }) { l ->
                        val col = when (l.level) { "ERROR" -> c.err; "WARN" -> c.warn; else -> c.fg2 }
                        FText(remember(l.n) { redactLog(l.text, hosts) }, 11.sp, color = col, mono = true, lineHeight = 15.sp, modifier = Modifier.padding(vertical = 1.dp))
                    }
                }
            }
        }
    }
}
