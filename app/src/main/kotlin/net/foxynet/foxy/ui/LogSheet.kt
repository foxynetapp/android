package net.foxynet.foxy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.CompositionLocalProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.withContext
import net.foxynet.foxy.ui.theme.Foxy
import uniffi.foxy.logLevel
import uniffi.foxy.redactLog
import java.io.File
import java.io.RandomAccessFile

private data class LogLine(val n: Long, val level: String, val text: String)

private fun rank(level: String) = when (level) { "Error" -> 3; "Warn" -> 2; "Info" -> 1; else -> 0 }

/**
 * The live log: the engines' output of this session (`files/engines.log`), every line
 * redacted by core before it is shown (UUIDs, keys, passwords, URL userinfo, server hosts).
 */
@Composable
fun LogSheet(logFile: File, hosts: List<String>, onClose: () -> Unit) {
    val c = Foxy.colors
    val s = LocalStrings.current
    var lines by remember { mutableStateOf(listOf<LogLine>()) }
    var min by remember { mutableStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf(true) }
    var from by remember { mutableStateOf(0L) }
    var cleared by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(paused) {
        var pos = from
        var n = lines.lastOrNull()?.n ?: 0
        // polls only while the log is on screen (the VPN keeps the process alive in the background)
        if (!paused) lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { while (true) {
            val add = withContext(Dispatchers.IO) {
                if (!logFile.exists()) return@withContext emptyList()
                RandomAccessFile(logFile, "r").use { f ->
                    if (f.length() < pos) pos = 0 // a new session's log
                    f.seek(pos)
                    val bytes = ByteArray((f.length() - pos).coerceAtMost(256 * 1024).toInt())
                    f.readFully(bytes)
                    val text = bytes.decodeToString()
                    val complete = text.substringBeforeLast('\n', "")
                    pos += complete.toByteArray().size + if (complete.isEmpty()) 0 else 1
                    complete.lines().filter { it.isNotBlank() }.map { LogLine(++n, logLevel(it), redactLog(it, hosts)) }
                }
            }
            from = pos
            if (add.isNotEmpty()) lines = (lines + add).takeLast(2000)
            delay(1000)
        } }
    }
    val shown = lines.filter { rank(it.level) >= min }
    LaunchedEffect(shown.size, follow) { if (follow && shown.isNotEmpty()) list.scrollToItem(shown.lastIndex) }
    SheetFrame(s.t("ui-log-title") + if (paused) " · " + s.t("ui-log-paused") else "", onClose, fixedHeight = 740.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "ui-log-all", 1 to "ui-log-info-up", 2 to "ui-log-warn-up", 3 to "ui-log-errors").forEach { (r, k) -> Chip(s.t(k), min == r) { min = r } }
            }
            RoundButton(Icon.Clear, s.t("ui-log-clear"), 48.dp, tint = c.muted, iconSize = 18.dp) { lines = emptyList(); cleared = true }
            RoundButton(if (paused) Icon.Play else Icon.Pause, s.t("ui-log-pause"), 48.dp, tint = if (paused) c.fg else c.muted, iconSize = 18.dp) { paused = !paused }
            RoundButton(Icon.Follow, s.t("ui-log-follow"), 48.dp, tint = if (follow) c.fg else c.muted, iconSize = 18.dp) { follow = !follow }
        }
        // log text reads left to right in RTL too
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(12.dp)).background(c.field).padding(10.dp).semantics { },
                state = list,
            ) {
                if (shown.isEmpty()) item { FText(s.t(if (cleared) "ui-log-cleared" else "ui-log-nothing"), 12.sp, color = c.muted) }
                items(shown, key = { it.n }) { l ->
                    val col = when (l.level) { "Error" -> c.err; "Warn" -> c.warn; else -> c.fg2 }
                    FText(l.text, 11.sp, color = col, mono = true, lineHeight = 15.sp, modifier = Modifier.padding(vertical = 1.dp))
                }
            }
        }
    }
}
