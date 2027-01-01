package com.ltots.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ltots.app.crash.CrashLog
import com.ltots.app.crash.CrashNotify
import com.ltots.app.ui.components.DeleteDialog
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.components.SectionTitle
import com.ltots.app.ui.glass.GlassPanel
import com.ltots.app.ui.theme.LocalPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings › Reports: every crash, freeze and stop LToTS recorded, newest first. Tap one to
 * read it (Copy, Share, Delete). "Export reports" puts all of them in one zip to send or save.
 */
@Composable
fun CrashReportsCard() {
    val pal = LocalPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Reloaded each time the page comes back (after reading or deleting a report).
    var reload by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reload++ }
    val reports by produceState(emptyList<CrashLog.Entry>(), reload) {
        value = withContext(Dispatchers.IO) { runCatching { CrashLog.list(context) }.getOrDefault(emptyList()) }
    }
    var showAll by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val fmt = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }

    // One zip with everything in it: sent with another app, or saved where you pick.
    var zip by remember { mutableStateOf<java.io.File?>(null) }
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    fun export() {
        scope.launch {
            zip = withContext(Dispatchers.IO) { runCatching { CrashLog.zip(context) }.getOrNull() }
            if (zip == null) say("Couldn't put the reports together")
        }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                // (Made again: LToTS may have been closed while you picked the place.)
                runCatching { context.contentResolver.openOutputStream(uri)!!.use { out -> CrashLog.zip(context)!!.inputStream().use { it.copyTo(out) } } }.isSuccess
            }
            say(if (ok) "Reports saved" else "Couldn't save the reports there")
        }
    }
    zip?.let { f ->
        AlertDialog(
            onDismissRequest = { zip = null },
            title = { Text("Export reports") },
            text = { Text("${reports.size} report${if (reports.size == 1) "" else "s"} in one file, ${f.name}. They describe what LToTS was doing, including the song and the phone's model.") },
            confirmButton = {
                TextButton({
                    runCatching {
                        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".reports", f)
                        context.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    .apply { clipData = android.content.ClipData.newRawUri(f.name, uri) },
                                "Send reports",
                            ),
                        )
                    }.onFailure { say("No app to send them with") }
                    zip = null
                }) { Text("Send") }
            },
            dismissButton = {
                TextButton({
                    zip = null
                    runCatching { saver.launch(f.name) }.onFailure { say("No app to save files with") }
                }) { Text("Save to a file") }
            },
        )
    }

    GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
        Column(Modifier.padding(16.dp)) {
            SectionTitle("Reports")
            Text(
                if (reports.isEmpty()) "No crashes recorded. If LToTS ever crashes, freezes or is stopped while playing, the report shows up here."
                else "Crashes, freezes and times Android stopped LToTS while it played. Tap one to read, copy or share it. " +
                    "They stay in LToTS until you export or delete them.",
                color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp),
            )
            val shown = if (showAll) reports else reports.take(6)
            shown.forEach { e ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .clickable { runCatching { context.startActivity(CrashNotify.openIntent(context, e.file, clearTask = false)) } }
                        .padding(horizontal = 8.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(e.kind.label, color = if (e.kind.opensScreen) pal.accent else pal.text, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.width(8.dp))
                            Text(fmt.format(Date(e.at)), color = pal.textFaint, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(e.summary, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (reports.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (reports.size > 6) {
                        Pill(if (showAll) "Fewer" else "All ${reports.size}", false, { showAll = !showAll })
                        Spacer(Modifier.width(8.dp))
                    }
                    Pill("Export reports", true, { export() })
                    Spacer(Modifier.width(8.dp))
                    Pill("Delete all", false, { confirmClear = true })
                }
            }
            ReliabilityRow()
        }
    }
    if (confirmClear) {
        DeleteDialog(
            "Delete all crash reports?",
            "They're removed from LToTS. Files you exported stay.",
            onDismiss = { confirmClear = false },
        ) {
            confirmClear = false
            scope.launch {
                withContext(Dispatchers.IO) { CrashLog.deleteAll(context) }
                reload++
            }
        }
    }
}
