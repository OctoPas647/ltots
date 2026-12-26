package com.ltots.app.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ltots.app.crash.ExitScanner
import com.ltots.app.crash.OemBatteryGuide
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.components.SectionTitle
import com.ltots.app.ui.glass.GlassPanel
import com.ltots.app.ui.theme.LocalPalette

/**
 * At the top of Profile, only after the phone really ended LToTS in the middle of a song: how to
 * stop that on this phone. Dismissed, it stays away unless it happens again.
 */
@Composable
internal fun ReliabilitySuggestion() {
    val context = LocalContext.current
    val pal = LocalPalette.current
    var show by remember { mutableStateOf(ExitScanner.suggestReliability(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { show = ExitScanner.suggestReliability(context) }
    if (!show) return
    GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
        Column(Modifier.padding(16.dp)) {
            SectionTitle("The phone stopped your music")
            Text(
                "It closed LToTS while a song was playing. On this phone these settings prevent that:",
                color = pal.textDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp),
            )
            GuideSteps(onDismiss = { ExitScanner.dismissReliability(context); show = false })
        }
    }
    Spacer(Modifier.height(12.dp))
}

/** Always there, under Profile › Crash reports: the same steps, folded away until wanted. */
@Composable
internal fun ReliabilityRow() {
    val pal = LocalPalette.current
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { open = !open }.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Background playback reliability", color = pal.text, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                Text("If the music stops by itself with the screen off", color = pal.textFaint, style = MaterialTheme.typography.bodySmall)
            }
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Close" else "Open", tint = pal.textDim)
        }
        AnimatedVisibility(open) { Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) { GuideSteps() } }
    }
}

@Composable
private fun GuideSteps(onDismiss: (() -> Unit)? = null) {
    val context = LocalContext.current
    val pal = LocalPalette.current
    val guide = remember { OemBatteryGuide.guide() }
    var exempt by remember { mutableStateOf(OemBatteryGuide.isExempt(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { exempt = OemBatteryGuide.isExempt(context) }
    fun orSay(opened: Boolean) {
        if (!opened) Toast.makeText(context, "Couldn't open the settings. Please open them yourself.", Toast.LENGTH_LONG).show()
    }
    Text(guide.oem.label, color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 4.dp))
    guide.steps.forEachIndexed { i, step ->
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text("${i + 1}.", color = pal.accent, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(20.dp))
            Text(step, color = pal.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        }
    }
    Text(
        if (exempt) "Android's own battery optimisation already leaves LToTS alone." else "Names can differ a little between versions.",
        color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp),
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Pill("Open settings", true, { orSay(OemBatteryGuide.open(context)) })
        if (!exempt) {
            Spacer(Modifier.width(8.dp))
            Pill("Allow in background", false, { orSay(OemBatteryGuide.askAndroid(context)) })
        }
        if (onDismiss != null) {
            Spacer(Modifier.width(8.dp))
            Pill("Dismiss", false, onDismiss)
        }
    }
}
