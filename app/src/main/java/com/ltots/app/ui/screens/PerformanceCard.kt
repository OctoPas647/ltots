package com.ltots.app.ui.screens

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ltots.app.ui.PerfDay
import com.ltots.app.ui.PerfLog
import com.ltots.app.ui.PerfRow
import com.ltots.app.ui.components.DeleteDialog
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.components.SectionTitle
import com.ltots.app.ui.components.SwitchRow
import com.ltots.app.ui.describe
import com.ltots.app.ui.glass.GlassPanel
import com.ltots.app.ui.perfSummary
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Profile › Performance: how smoothly each part of LToTS drew over the last 7 days, the parts
 * with the most stutters first, so it's clear where smoothing work matters most. Share log sends
 * the whole log as text. See [PerfLog].
 */
@Composable
fun PerformanceCard() {
    val pal = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled by PerfLog.enabled.collectAsStateWithLifecycle()
    val overlay by PerfLog.overlay.collectAsStateWithLifecycle()
    // Read again each time the page comes back, and after Delete.
    var reload by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reload++ }
    val saved by PerfLog.saved.collectAsStateWithLifecycle()
    val days by produceState(emptyList<PerfDay>(), reload, saved) {
        value = withContext(Dispatchers.IO) { runCatching { PerfLog.days() }.getOrDefault(emptyList()) }
    }
    var thisVersion by remember { mutableStateOf(true) }
    var showAll by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val rows: List<PerfRow> = remember(days, thisVersion) { perfSummary(days, if (thisVersion) PerfLog.version else null) }

    GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
        Column(Modifier.padding(16.dp)) {
            SectionTitle("Performance")
            Text(
                "How smoothly each part of LToTS draws on this phone, kept for 7 days. The parts with the most stutters " +
                    "are at the top. fps = frames per second while something moves (of what the screen can show); " +
                    "a stutter is a frame that took 3× longer than the screen allows, a hitch you can see.",
                color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp),
            )
            SwitchRow(
                "Track smoothness", enabled, { PerfLog.setEnabled(it) },
                sub = "Counts every frame while LToTS is open and the screen is on. Android already times each frame for " +
                    "Smoothness, so this costs next to nothing.",
            )
            SwitchRow(
                "FPS counter on screen", overlay, { PerfLog.setOverlay(it) },
                sub = "A small counter at the top of the screen with the frames per second right now (orange when it drops).",
            )

            Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill("This version", thisVersion, { thisVersion = true })
                Spacer(Modifier.width(8.dp))
                Pill("All 7 days", !thisVersion, { thisVersion = false })
            }
            if (rows.isEmpty()) {
                Text(
                    if (enabled) "Nothing counted yet. Use LToTS for a while (switch tabs, scroll) and come back."
                    else "Tracking is off.",
                    color = pal.textDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp),
                )
            }
            val shown = if (showAll) rows else rows.take(8)
            shown.forEach { r ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 5.dp)) {
                    Text(
                        r.title, color = if (r.stutterRate >= 5.0) pal.accent else pal.text,
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(r.describe(), color = pal.textDim, style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (rows.size > 8) {
                    Pill(if (showAll) "Fewer" else "All ${rows.size}", false, { showAll = !showAll })
                    Spacer(Modifier.width(8.dp))
                }
                Pill("Share log", false, {
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { PerfLog.flush(); PerfLog.shareText() }
                        runCatching {
                            context.startActivity(
                                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share performance log"),
                            )
                        }
                    }
                })
                Spacer(Modifier.width(8.dp))
                Pill("Delete log", false, { confirmClear = true }, enabled = days.isNotEmpty())
            }
        }
    }
    if (confirmClear) {
        DeleteDialog(
            "Delete the performance log?",
            "Everything counted so far is removed. Tracking carries on if it's on.",
            onDismiss = { confirmClear = false },
        ) {
            scope.launch {
                withContext(Dispatchers.IO) { PerfLog.clear() }
                reload++
            }
        }
    }
}
