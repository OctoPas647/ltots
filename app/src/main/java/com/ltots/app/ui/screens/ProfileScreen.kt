package com.ltots.app.ui.screens

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.WbIncandescent
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ltots.app.audio.AudioEngine
import com.ltots.app.ui.topInset
import com.ltots.app.audio.BiquadCoefs
import com.ltots.app.audio.EqDefaults
import com.ltots.app.audio.EqMath
import com.ltots.app.audio.EqSmooth
import com.ltots.app.audio.EqState
import com.ltots.app.audio.EqTone
import com.ltots.app.data.EqProfiles
import com.ltots.app.data.SongSort
import com.ltots.app.data.ThemeConfig
import com.ltots.app.data.Users
import com.ltots.app.profiles.ProfileTransfer
import com.ltots.app.profiles.UserSwitch
import com.ltots.app.ui.bottomChrome
import com.ltots.app.ui.components.DeleteDialog
import com.ltots.app.ui.components.Pill
import com.ltots.app.ui.components.PillRow
import com.ltots.app.ui.components.RenameDialog
import com.ltots.app.ui.components.SectionTitle
import com.ltots.app.ui.components.SwitchRow
import com.ltots.app.ui.components.formatDb
import com.ltots.app.ui.components.formatFreq
import com.ltots.app.ui.glass.GlassPanel
import com.ltots.app.ui.theme.LocalPalette
import com.ltots.app.ui.theme.ThemeState
import com.ltots.app.ui.theme.toColor
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.pow

/** The pages behind the Settings tab. */
enum class SettingsPage(val title: String, val about: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    LOOK("Look", "Themes, glass, visualizer, light", Icons.Rounded.Palette),
    SOUND("Sound", "EQ profiles, pitch, fades, sleep timer", Icons.Rounded.GraphicEq),
    BATTERY("Battery", "Rest, screen off, battery card", Icons.Rounded.BatteryChargingFull),
    LIBRARY("Library & accounts", "Users, YouTube Music, song finder, downloads", Icons.Rounded.LibraryMusic),
    REPORTS("Reports", "Crash reports, performance, export", Icons.Rounded.Description),
}

/**
 * Settings: what's switched most, as tiles to tap, and under them a menu with a page for everything else
 * ([SettingsPageScreen], and Look). Together they fill the screen, whatever its height: the tiles take
 * what the menu leaves. On a small screen, or with large text, the page scrolls.
 */
@Composable
fun SettingsScreen(onOpen: (SettingsPage) -> Unit) {
    val pal = LocalPalette.current
    val users by Users.users.collectAsStateWithLifecycle()
    val activeId by Users.active.collectAsStateWithLifecycle()
    val me = users.firstOrNull { it.id == activeId }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val tiles = quickTiles()
    val rows = tiles.chunked(TILES_ACROSS)
    // Everything but the tiles, measured: what's left of the screen is theirs.
    var head by remember { mutableStateOf(0) }
    var menu by remember { mutableStateOf(0) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val left = with(density) { maxHeight - head.toDp() - menu.toDp() } - topInset() - bottomChrome() + 20.dp - TILE_GAP * rows.size
        val tile = (left / rows.size).coerceIn(74.dp, 168.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = topInset()).padding(horizontal = 14.dp)) {
            Column(Modifier.onSizeChanged { head = it.height }) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Settings", style = MaterialTheme.typography.displaySmall, color = pal.text)
                        Text("Tap to switch, hold for more", color = pal.textDim, style = MaterialTheme.typography.bodySmall)
                    }
                    Box(Modifier.clip(CircleShape).clickable { onOpen(SettingsPage.LIBRARY) }) { Avatar(me?.name ?: "?", active = true, size = 44) }
                }
                // Only after the phone ended LToTS mid-song, until dismissed.
                ReliabilitySuggestion()
            }
            rows.forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = TILE_GAP), horizontalArrangement = Arrangement.spacedBy(TILE_GAP)) {
                    row.forEach { t -> QuickTileView(t, Modifier.weight(1f).height(tile)) { onOpen(t.page) } }
                    repeat(TILES_ACROSS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Box(Modifier.onSizeChanged { menu = it.height }) {
                GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
                    Column(Modifier.padding(vertical = 4.dp)) { SettingsPage.entries.forEach { p -> SettingsRow(p.icon, p.title, p.about) { onOpen(p) } } }
                }
            }
            // (The bars' own space, without the extra a long list wants.)
            Spacer(Modifier.height((bottomChrome() - 20.dp).coerceAtLeast(0.dp)))
        }
    }
}

private const val TILES_ACROSS = 3
private val TILE_GAP = 8.dp

/** One thing to switch: [state] says how it is, [page] has the rest of it. */
internal class QuickTile(
    val title: String, val state: String, val on: Boolean, val icon: androidx.compose.ui.graphics.vector.ImageVector, val page: SettingsPage, val onTap: () -> Unit,
)

@Composable
private fun quickTiles(): List<QuickTile> {
    val context = LocalContext.current
    val s by AudioEngine.settings.collectAsStateWithLifecycle()
    val look by ThemeState.config.collectAsStateWithLifecycle()
    val eq by AudioEngine.effectiveEq.collectAsStateWithLifecycle()
    val timer by com.ltots.app.playback.SleepTimer.state.collectAsStateWithLifecycle()
    fun sound(t: (com.ltots.app.data.AppSettings) -> com.ltots.app.data.AppSettings) = AudioEngine.updateSettings(t)
    fun look(t: (ThemeConfig) -> ThemeConfig) = ThemeState.update(t)
    fun onOff(on: Boolean) = if (on) "On" else "Off"
    val styles = com.ltots.app.data.PlayingStyle.entries
    return listOf(
        QuickTile("Equalizer", onOff(eq.enabled), eq.enabled, Icons.Rounded.GraphicEq, SettingsPage.SOUND) { AudioEngine.updateEq { it.copy(enabled = !it.enabled) } },
        QuickTile("Fade songs", if (s.crossfade) "${s.crossfadeSeconds} s" else "Off", s.crossfade, Icons.Rounded.Tune, SettingsPage.SOUND) { sound { it.copy(crossfade = !it.crossfade) } },
        QuickTile("Sleep timer", timer?.let { t -> android.text.format.DateUtils.formatDateTime(context, System.currentTimeMillis() + (t.endsAt - android.os.SystemClock.elapsedRealtime()), android.text.format.DateUtils.FORMAT_SHOW_TIME).let { "Until $it" } } ?: "${s.sleepMinutes} min",
            timer != null, Icons.Rounded.Bedtime, SettingsPage.SOUND) { com.ltots.app.playback.SleepTimer.toggle(context) },
        QuickTile("Playing page", look.playingStyle.label, look.playingStyle != styles.first(), Icons.Rounded.MusicNote, SettingsPage.LOOK) { look { it.copy(playingStyle = styles[(it.playingStyle.ordinal + 1) % styles.size]) } },
        QuickTile("Visualizer", if (look.visualizerFps > 0) "${look.visualizerFps} fps" else "Off", look.visualizerFps > 0, Icons.Rounded.Equalizer, SettingsPage.LOOK) { look { it.copy(visualizerFps = if (it.visualizerFps > 0) 0 else 30) } },
        QuickTile("Cover light", onOff(look.gradientFlow), look.gradientFlow, Icons.Rounded.WbIncandescent, SettingsPage.LOOK) { look { it.copy(gradientFlow = !it.gradientFlow) } },
        QuickTile("Beat", onOff(look.coverBeat), look.coverBeat, Icons.Rounded.Favorite, SettingsPage.LOOK) { look { it.copy(coverBeat = !it.coverBeat) } },
        QuickTile("Rest", if (s.restAfterSeconds > 0) "After ${s.restAfterSeconds} s" else "Never", s.restAfterSeconds > 0, Icons.Rounded.BatteryChargingFull, SettingsPage.BATTERY) { sound { it.copy(restAfterSeconds = if (it.restAfterSeconds > 0) 0 else 10) } },
        QuickTile("Swipe pages", onOff(look.swipeTabs), look.swipeTabs, Icons.Rounded.Swipe, SettingsPage.LOOK) { look { it.copy(swipeTabs = !it.swipeTabs) } },
    )
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun QuickTileView(t: QuickTile, modifier: Modifier, onMore: () -> Unit) {
    val pal = LocalPalette.current
    val ink = pal.text
    Column(
        modifier.clip(RoundedCornerShape(22.dp)).background(if (t.on) pal.accent.copy(alpha = 0.24f) else pal.text.copy(alpha = 0.08f))
            .combinedClickable(onLongClickLabel = "More about ${t.title}", onLongClick = onMore, onClick = t.onTap)
            .semantics(mergeDescendants = true) { toggleableState = androidx.compose.ui.state.ToggleableState(t.on) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Icon(t.icon, null, tint = if (t.on) pal.accent else pal.textDim, modifier = Modifier.size(24.dp))
        Column {
            Text(t.title, color = ink, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.state, color = ink.copy(alpha = 0.72f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A row that opens something. */
@Composable
private fun SettingsRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, about: String, onClick: () -> Unit) {
    val pal = LocalPalette.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = pal.accent, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = pal.text, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge)
            Text(about, color = pal.textDim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = pal.textDim)
    }
}

/** The title of a page behind Settings, with the way back. */
@Composable
internal fun SettingsBack(onBack: () -> Unit) {
    com.ltots.app.ui.glass.GlassCircleButton(onBack, Modifier.padding(top = 10.dp).size(40.dp)) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Settings", tint = LocalPalette.current.text, modifier = Modifier.size(22.dp))
    }
}

/** A page behind Settings (Look has a screen of its own). [onOpenSound]: output and signal path. */
@Composable
fun SettingsPageScreen(page: SettingsPage, onBack: () -> Unit, onOpenRooms: () -> Unit, onOpenSound: () -> Unit) {
    val pal = LocalPalette.current
    val context = LocalContext.current
    val files = rememberProfileFiles()
    // (The page itself can be scrolled far down: it's the one thing tests look for.)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = topInset()).padding(horizontal = 14.dp)) {
        SettingsBack(onBack)
        Text(page.title, style = MaterialTheme.typography.displaySmall, color = pal.text, modifier = Modifier.padding(top = 8.dp, bottom = 14.dp))
        when (page) {
            SettingsPage.LOOK -> {}
            SettingsPage.SOUND -> {
                EqProfilesCard(onExport = { name, eq -> files.export(ProfileTransfer.fileName("EQ", name)) { ProfileTransfer.eqJson(name, eq) } }, onImport = files.import)
                Spacer(Modifier.height(12.dp))
                GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        SettingsRow(Icons.Rounded.Speaker, "Output & signal path", "What the music goes through, and where to", onOpenSound)
                        SettingsRow(Icons.Rounded.Devices, "Rooms", "Play on your other phones too", onOpenRooms)
                    }
                }
                Spacer(Modifier.height(12.dp))
                SettingsCard { PitchSettings(); CrossfadeSettings(); SleepTimerSettings() }
            }
            SettingsPage.BATTERY -> {
                // How the last listening session played.
                BatteryStatsCard()
                SettingsCard { PowerSavingSettings(); ScreenOffSettings(); ScreenOnSettings(); ScreenSpeedSettings() }
            }
            SettingsPage.LIBRARY -> {
                UsersCard(onExport = { id, name -> files.export(ProfileTransfer.fileName("user", name)) { ProfileTransfer.userJson(context, id) } }, onImport = files.import)
                Spacer(Modifier.height(12.dp))
                SettingsCard {
                    SectionTitle("Accounts · YouTube Music & song finder")
                    com.ltots.app.ui.components.FinderAccounts()
                    Spacer(Modifier.height(10.dp))
                    YouTubeSwitchSetting()
                    LibrarySettings()
                    AiLyricsSetting()
                    DownloadSettingsSection()
                }
                FilesNote()
            }
            SettingsPage.REPORTS -> {
                CrashReportsCard()
                Spacer(Modifier.height(12.dp))
                PerformanceCard()
                Text(
                    "LToTS ${appVersion(context)}", color = pal.textFaint, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                )
            }
        }
        Spacer(Modifier.height(bottomChrome()))
    }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) =
    GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) { Column(Modifier.padding(16.dp)) { content() } }

@Composable
private fun FilesNote() = Text(
    "Exported profiles are small files you can keep, send or import on another phone: a look profile, an EQ profile, or a whole user " +
        "with all of theirs. Any Import button takes any of them.",
    color = LocalPalette.current.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
)

/** What comes under the looks on the Look page: the look profiles, and what's the same in all of them. */
@Composable
internal fun LookMore() {
    val context = LocalContext.current
    val files = rememberProfileFiles()
    LookProfilesCard(
        onExport = { name, look -> files.export(ProfileTransfer.fileName("look", name)) { ProfileTransfer.lookJson(context, name, look) } },
        onImport = files.import,
    )
    Spacer(Modifier.height(12.dp))
    SettingsCard { ScreenSettings() }
    FilesNote()
}

/** One "save as" and one "open" for every export and import on a page. */
private class ProfileFiles(val export: (String, () -> String) -> Unit, val import: () -> Unit)

@Composable
private fun rememberProfileFiles(): ProfileFiles {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // In a file until the place is picked: LToTS may be closed meanwhile, and the place would get an empty file.
    val waiting = remember { java.io.File(context.cacheDir, "profile-export.json") }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = runCatching { waiting.readText() }.getOrNull()
        waiting.delete()
        if (uri == null || text == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = ProfileTransfer.write(context, uri, text)
            Toast.makeText(context, if (ok) "Exported." else "Couldn't save the file there.", Toast.LENGTH_SHORT).show()
        }
    }
    fun export(fileName: String, text: () -> String) {
        if (runCatching { waiting.writeText(text()) }.isFailure) return
        runCatching { exporter.launch(fileName) }.onFailure {
            Toast.makeText(context, "No app to save files with.", Toast.LENGTH_SHORT).show()
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = ProfileTransfer.read(context, uri)
            val msg = if (text == null) "Couldn't read that file." else ProfileTransfer.message(ProfileTransfer.import(context, text))
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
    fun import() {
        runCatching { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream", "*/*")) }.onFailure {
            Toast.makeText(context, "No app to open files with.", Toast.LENGTH_SHORT).show()
        }
    }
    return ProfileFiles(::export, ::import)
}

// ---- users ---------------------------------------------------------------------------------

@Composable
private fun UsersCard(onExport: (id: String, name: String) -> Unit, onImport: () -> Unit) {
    val pal = LocalPalette.current
    val users by Users.users.collectAsStateWithLifecycle()
    val activeId by Users.active.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
        Column(Modifier.padding(16.dp)) {
            CardHeader("Users", "${users.size} of ${Users.MAX}", onImport)
            Text(
                "Everyone has their own looks, EQs, settings and each song's own sound. Tap someone to switch.",
                color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp),
            )
            users.forEach { u ->
                val on = u.id == activeId
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(if (on) pal.accent.copy(alpha = 0.14f) else Color.Transparent)
                        .clickable(enabled = !on) { UserSwitch.switchTo(u.id) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(u.name, active = on, size = 36)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(u.name, color = if (on) pal.accent else pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (on) "In use" else "Tap to switch", color = pal.textFaint, style = MaterialTheme.typography.bodySmall)
                    }
                    SmallAction(Icons.Rounded.Edit, "Rename ${u.name}") { renaming = u.id }
                    SmallAction(Icons.Rounded.FileUpload, "Export ${u.name}") { onExport(u.id, u.name) }
                    if (users.size > 1) SmallAction(Icons.Rounded.Delete, "Delete ${u.name}") { deleting = u.id }
                }
            }
            if (users.size < Users.MAX) AddRow("Add user") { Users.add() }
        }
    }
    renaming?.let { id ->
        RenameDialog("Rename user", users.firstOrNull { it.id == id }?.name ?: "", onDismiss = { renaming = null }) { Users.rename(id, it) }
    }
    deleting?.let { id ->
        val name = users.firstOrNull { it.id == id }?.name ?: ""
        DeleteDialog(
            "Delete \"$name\"?",
            "Their looks, EQs, settings and every song's own sound are removed. Export them first to keep a copy. Can't be undone.",
            onDismiss = { deleting = null },
        ) { UserSwitch.delete(id) }
    }
}

/** A round badge with the first letter of a name. */
@Composable
private fun Avatar(name: String, active: Boolean, size: Int) {
    val pal = LocalPalette.current
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(if (active) pal.accent else pal.text.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().firstOrNull()?.uppercase() ?: "?",
            color = if (active) pal.onAccent else pal.text, fontWeight = FontWeight.Bold,
            style = if (size >= 40) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
        )
    }
}

// ---- look profiles ---------------------------------------------------------------------------

@Composable
private fun LookProfilesCard(onExport: (String, ThemeConfig) -> Unit, onImport: () -> Unit) {
    val pal = LocalPalette.current
    val profiles by ThemeState.profiles.collectAsStateWithLifecycle()
    val active by ThemeState.activeProfile.collectAsStateWithLifecycle()
    val cfg by ThemeState.config.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf<Int?>(null) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
        Column(Modifier.padding(16.dp)) {
            CardHeader("Look profiles", "${profiles.size} of ${ThemeState.MAX_PROFILES}", onImport)
            Text(
                "Change a look further up; it saves into the one in use. Tap one here to see what it holds.",
                color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp),
            )
            profiles.forEachIndexed { i, p ->
                val inUse = i == active
                val look = if (inUse) cfg else p.look
                ProfileCardRow(
                    name = p.name,
                    status = (if (inUse) "In use · " else "") + ThemeState.themeName(look),
                    inUse = inUse,
                    open = expanded == i,
                    onToggle = { expanded = if (expanded == i) null else i },
                    leading = { LookDot(look) },
                ) {
                    LookValues(look)
                    FlowPills {
                        if (!inUse) Pill("Use", true, { ThemeState.selectProfile(i) })
                        Pill("Rename", false, { renaming = i })
                        Pill("Export", false, { onExport(p.name, look) })
                        if (profiles.size > 1) Pill("Delete", false, { deleting = i })
                    }
                }
            }
            if (profiles.size < ThemeState.MAX_PROFILES) AddRow("New look profile (a copy of the one in use)") { ThemeState.addProfile() }
        }
    }
    renaming?.let { i ->
        RenameDialog("Rename look profile", profiles.getOrNull(i)?.name ?: "", onDismiss = { renaming = null }) { ThemeState.renameProfile(i, it) }
    }
    deleting?.let { i ->
        val name = profiles.getOrNull(i)?.name ?: ""
        DeleteDialog("Delete \"$name\"?", "This look profile and its settings are removed. Can't be undone.", onDismiss = { deleting = null }) {
            ThemeState.deleteProfile(i)
            expanded = null
        }
    }
}

/** What a look holds, in a few short lines. */
@Composable
private fun LookValues(t: ThemeConfig) {
    val visual = when {
        t.iconMode -> "Icon"
        t.spectrumAroundCover -> "Around the cover · " + t.ringLayout.label
        else -> "Behind the cover · " + t.behindLayout.label
    }
    Column(Modifier.padding(bottom = 8.dp)) {
        ValueRow("Theme", ThemeState.themeName(t))
        ValueRow("Accent", hex(t.accent), swatch = t.accent.toColor())
        if (!t.pureBlack) ValueRow("Glow", hex(t.glow), swatch = t.glow.toColor())
        ValueRow("Glass", "blur ${t.blurDp.toInt()} dp · refraction ${pct(t.refraction)} · frost ${pct(t.glassTint / 0.7f)} · rim ${pct(t.rimLight)}")
        ValueRow("Shape", "corners ${t.cornerDp.toInt()} dp · cover ${pct(t.coverOpacity)}")
        if (!t.pureBlack) ValueRow(
            "Background",
            (if (t.darkMode) "dark" else "light") + " · " + (if (t.animateBackground) "moving ${"%.1f".format(Locale.ROOT, t.animationSpeed)}×" else "still") +
                (if (t.artworkBackground) " · album art glow" else ""),
        )
        ValueRow("Visualizer", visual)
        ValueRow(
            "Style",
            t.spectrumStyle.label + " · strength ${pct(t.spectrumOpacity)} · " + (if (t.visualizerFps == 0) "off" else "${t.visualizerFps} fps") +
                " · ${t.analyzerBands} bars",
        )
        ValueRow(
            "Extras",
            listOfNotNull(
                "before-EQ outline".takeIf { t.showPreEqGhost },
                "freezes when music stops".takeIf { t.freezeVisualizer },
                "Gradient flow".takeIf { t.gradientFlow },
            ).joinToString(" · ").ifEmpty { "none" },
        )
    }
}

private fun hex(argb: Long) = "#%06X".format(Locale.ROOT, argb and 0xFFFFFF)
private fun pct(v: Float) = "%.0f%%".format(Locale.ROOT, v * 100)

// ---- EQ profiles -----------------------------------------------------------------------------

@Composable
private fun EqProfilesCard(onExport: (String, EqState) -> Unit, onImport: () -> Unit) {
    val pal = LocalPalette.current
    val items by EqProfiles.items.collectAsStateWithLifecycle()
    val active by EqProfiles.active.collectAsStateWithLifecycle()
    val eq by AudioEngine.effectiveEq.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf<Int?>(null) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    var deleting by remember { mutableStateOf<Int?>(null) }
    GlassPanel(Modifier.fillMaxWidth(), tintBoost = 0.05f) {
        Column(Modifier.padding(16.dp)) {
            CardHeader("EQ profiles", "${items.size} of ${EqProfiles.MAX}", onImport)
            Text(
                "Saved EQs to load on the EQ tab. Loading one puts it into the EQ you're editing there (the default, or this song's).",
                color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp),
            )
            if (items.isEmpty()) {
                Text("None yet.", color = pal.textDim, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(4.dp))
            }
            items.forEachIndexed { i, p ->
                val inUse = i == active && EqTone.sameShape(p.eq, eq)
                ProfileCardRow(
                    name = p.name,
                    status = (if (inUse) "In use · " else "") + eqSummary(p.eq),
                    inUse = inUse,
                    open = expanded == i,
                    onToggle = { expanded = if (expanded == i) null else i },
                    leading = { EqThumb(p.eq) },
                ) {
                    EqValues(p.eq)
                    FlowPills {
                        if (!inUse) Pill("Load", true, {
                            EqProfiles.pick(i)?.let { e ->
                                AudioEngine.updateEq { e.copy(enabled = true, bands = e.bands.map { it.copy(id = EqDefaults.newId()) }) }
                            }
                        })
                        Pill("Rename", false, { renaming = i })
                        Pill("Export", false, { onExport(p.name, p.eq) })
                        Pill("Delete", false, { deleting = i })
                    }
                }
            }
            if (items.size < EqProfiles.MAX) AddRow("Save the current EQ as a new profile") { EqProfiles.addCurrent(eq) }
        }
    }
    renaming?.let { i ->
        RenameDialog("Rename EQ profile", items.getOrNull(i)?.name ?: "", onDismiss = { renaming = null }) { EqProfiles.rename(i, it) }
    }
    deleting?.let { i ->
        val name = items.getOrNull(i)?.name ?: ""
        DeleteDialog("Delete \"$name\"?", "This EQ profile is removed. The EQ you're using now stays as it is.", onDismiss = { deleting = null }) {
            EqProfiles.delete(i)
            expanded = null
        }
    }
}

private fun eqSummary(e: EqState): String =
    (if (e.enabled) "" else "off · ") + "${e.bands.size} band${if (e.bands.size == 1) "" else "s"}" +
        (if (e.preampDb != 0f) " · preamp ${formatDb(e.preampDb)}" else "")

@Composable
private fun EqValues(e: EqState) {
    val pal = LocalPalette.current
    Column(Modifier.padding(bottom = 8.dp)) {
        ValueRow("EQ", if (e.enabled) "on" else "off")
        ValueRow("Level", "preamp ${formatDb(e.preampDb)} · automatic headroom ${if (e.autoHeadroom) "on" else "off"} (${formatDb(-EqMath.peakBoostDb(e.copy(enabled = true)).toFloat())})")
        Spacer(Modifier.height(4.dp))
        FlowPills {
            e.bands.sortedBy { it.freqHz }.forEach { b ->
                Text(
                    formatFreq(b.freqHz) + " " + if (b.type.usesGain) formatDb(b.gainDb) else b.type.label,
                    color = if (b.enabled) pal.text else pal.textFaint, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(pal.text.copy(alpha = 0.07f)).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}

/** A tiny drawing of an EQ's curve, as it sounds. */
@Composable
private fun EqThumb(e: EqState) {
    val pal = LocalPalette.current
    val pts = remember(e) {
        val coefs = EqSmooth.filters(e).map { BiquadCoefs.design(it, 48000.0) }
        FloatArray(48) { i -> EqMath.responseDb(coefs, 20.0 * 1000.0.pow(i / 47.0), 48000.0).toFloat() }
    }
    val color = if (e.enabled) pal.accent else pal.textFaint
    Canvas(
        Modifier.size(44.dp, 28.dp).clip(RoundedCornerShape(8.dp)).background(pal.text.copy(alpha = 0.07f))
    ) {
        val mid = size.height / 2
        drawLine(pal.text.copy(alpha = 0.15f), Offset(0f, mid), Offset(size.width, mid), strokeWidth = 1f)
        val path = Path()
        pts.forEachIndexed { i, db ->
            val x = size.width * i / (pts.size - 1f)
            val y = mid - (db.coerceIn(-12f, 12f) / 12f) * (mid - 3f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
    }
}

// ---- app settings ----------------------------------------------------------------------------

/** What's the same whichever look is in use: the home-screen icon and the phone's bars. */
@Composable
private fun ScreenSettings() {
    val pal = LocalPalette.current
    val cfg by ThemeState.config.collectAsStateWithLifecycle()
    fun set(t: (ThemeConfig) -> ThemeConfig) = ThemeState.update(t)
    SectionTitle("Screen")
    val iconFollows by com.ltots.app.ui.IconColor.enabled.collectAsStateWithLifecycle()
    SwitchRow(
        "Icon follows the song colour", iconFollows, { on -> com.ltots.app.ui.IconColor.setEnabled(on) },
        sub = "The home-screen icon takes the same colour as the app (from the song's cover), in 20 shades. " +
            "It changes after you leave LToTS, while the music is paused (changing it mid-song makes some phones close the app). Off keeps the original icon.",
    )
    SwitchRow(
        "Hide navigation bar", cfg.hideNavBar, { on -> set { it.copy(hideNavBar = on) } },
        sub = "Swipe up from the bottom edge to bring it back for a moment.",
    )
    SwitchRow(
        "Hide status bar", cfg.hideStatusBar, { on -> set { it.copy(hideStatusBar = on) } },
        sub = "Clock and battery at the top. Swipe down from the top edge to see them.",
    )
    Text(
        "These stay the same whichever look profile is in use.",
        color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 10.dp),
    )
}

/** How often, and how elaborately, the screen is drawn. */
@Composable
private fun ScreenSpeedSettings() {
    val cfg by ThemeState.config.collectAsStateWithLifecycle()
    fun set(t: (ThemeConfig) -> ThemeConfig) = ThemeState.update(t)
    SectionTitle("Smoothness")
    SwitchRow(
        "Highest refresh rate", cfg.maxRefresh, { on -> set { it.copy(maxRefresh = on) } },
        sub = "Runs LToTS at your screen's top refresh rate (120 Hz) so scrolling and animations are as smooth as they can be. " +
            "Off lets the phone choose, which saves battery.",
    )
    SmoothnessSetting(cfg.effects) { m -> set { it.copy(effects = m) } }
}

@Composable
private fun LibrarySettings() {
    val pal = LocalPalette.current
    val settings by AudioEngine.settings.collectAsStateWithLifecycle()
    SectionTitle("Library")
    Text("Sort songs by", color = pal.text, style = MaterialTheme.typography.bodyMedium)
    PillRow(
        SongSort.entries.map { it to it.label }, settings.songSort,
        { s -> AudioEngine.updateSettings { it.copy(songSort = s) } },
        Modifier.padding(vertical = 8.dp),
    )
    Text(
        when (settings.songSort) {
            SongSort.TITLE -> "Songs in alphabetical order."
            SongSort.GENRE -> "Songs of the same genre play one after the other, related genres side by side (rock next to metal, soul next to R&B). Find genres on the Library page looks each song up online by its artist and title (Deezer, then Apple Music), so it doesn't depend on the file's tag; songs the databases don't know take their artist's usual genre, then the file's tag."
            SongSort.COLOR -> "Songs whose covers have the same colour play one after the other, from red round the rainbow to pink, then black, grey and white."
            SongSort.RANDOM -> "A new random order every time the app starts."
        } + " The Colour and Genre buttons on the Library page sort differently just until the app restarts, without changing this.",
        color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 10.dp),
    )
}

/** Letting the phone's own parts do the work. */
@Composable
private fun PowerSavingSettings() {
    val settings by AudioEngine.settings.collectAsStateWithLifecycle()
    val direct by AudioEngine.direct.collectAsStateWithLifecycle()
    val batteryEq by AudioEngine.batteryEqActive.collectAsStateWithLifecycle()
    val phoneEq by AudioEngine.phoneEq.status.collectAsStateWithLifecycle()
    SectionTitle("Playing")
    SwitchRow(
        "Power-saving playback", settings.directPlayback,
        { on -> AudioEngine.updateSettings { it.copy(directPlayback = on) } },
        sub = "When the EQ is off or flat and pitch and speed are original, the phone's audio chip plays " +
            "the music by itself and the processor sleeps — the biggest battery saving there is. " +
            "Switches back instantly when you change the EQ or pitch. " +
            if (direct) "Active now." else "Not active right now (something needs processing, or the chip can't play this file's format).",
    )
    BatteryEqRow(settings, direct, batteryEq, phoneEq)
    SwitchRow(
        "Battery-saving pitch & speed", settings.efficientPitch,
        { on -> AudioEngine.updateSettings { it.copy(efficientPitch = on) } },
        sub = "Uses the lighter Rubber Band engine: about half the processing (and battery) while pitch or speed is changed, with slightly less polished sound. Nothing runs at original pitch and speed either way." +
            if (settings.efficientPitch && settings.preserveFormants) " Not used while Natural voices is on: only the full engine keeps voices natural." else "",
    )
    SwitchRow(
        "Lightest speed engine", settings.lightestSpeed,
        { on -> AudioEngine.updateSettings { it.copy(lightestSpeed = on) } },
        sub = "Speed changes at original pitch use Sonic, Android's own simple speed changer, instead of Rubber Band: " +
            "far less processing (and battery), but it can sound a little choppy on music. Pitch changes and tape mode aren't affected " +
            "(tape mode is already the cheapest: plain resampling).",
    )
    SwitchRow(
        "Battery card", settings.batteryStats, { on -> AudioEngine.updateSettings { it.copy(batteryStats = on) } },
        sub = "Shows, at the top of this page, how your last listening session played: how much the audio chip played by " +
            "itself, how much was pre-rendered or processed, and how much battery the phone used meanwhile.",
    )
}

@Composable
private fun PitchSettings() {
    val settings by AudioEngine.settings.collectAsStateWithLifecycle()
    val bitPerfect by AudioEngine.output.bitPerfectStatus.collectAsStateWithLifecycle()
    SectionTitle("Pitch, speed & output")
    SwitchRow(
        "Remember pitch & speed per song", settings.perSongPitchSpeed,
        { on -> AudioEngine.updateSettings { it.copy(perSongPitchSpeed = on) } },
        sub = "Off: pitch and speed stay the same across songs.",
    )
    SwitchRow(
        "Natural voices when shifting pitch", settings.preserveFormants,
        { on -> AudioEngine.updateSettings { it.copy(preserveFormants = on) } },
        sub = "Keeps singers sounding like themselves instead of chipmunk/giant. Best for vocal tracks; off is a classic key change that suits full songs and instruments.",
    )
    SwitchRow(
        "Bit-perfect USB output", settings.bitPerfectUsb, { on -> AudioEngine.updateSettings { it.copy(bitPerfectUsb = on) } },
        sub = if (Build.VERSION.SDK_INT >= 34) "For a USB DAC (e.g. HD 599 via a dongle): Android's mixer is bypassed. Use the DAC's or phone's volume as usual. Status: $bitPerfect"
        else "Needs Android 14 or newer.",
    )
}

/** The on-device AI that times plain lyrics: on/off, and its speech model. */
@Composable
private fun AiLyricsSetting() {
    val pal = LocalPalette.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by AudioEngine.settings.collectAsStateWithLifecycle()
    val ready by com.ltots.app.lyrics.AiSync.modelReady.collectAsStateWithLifecycle()
    val status by com.ltots.app.lyrics.AiSync.status.collectAsStateWithLifecycle()
    SectionTitle("Lyrics AI")
    SwitchRow(
        "Time plain lyrics with AI", settings.aiLyrics, { on -> AudioEngine.updateSettings { it.copy(aiLyrics = on) } },
        sub = "When a song's lyrics have no timing anywhere, an on-device AI listens to the song and matches the words it hears " +
            "to the lyrics, so they follow along and can be tapped. Runs only when you tap the AI button on the lyrics card, or in " +
            "Prepare now (Sound). It takes a lot of processing. Nothing leaves the phone. Works best for English songs.",
    )
    val s = status
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when {
                s is com.ltots.app.lyrics.AiSync.Status.DownloadingModel -> "Downloading the speech model… ${(s.progress * 100).toInt()}%"
                ready -> "Speech model installed (English, ${com.ltots.app.lyrics.AiSync.MODEL_SIZE})."
                s is com.ltots.app.lyrics.AiSync.Status.Failed && s.key == null -> s.message
                else -> "Needs a speech model (English, ${com.ltots.app.lyrics.AiSync.MODEL_SIZE}), downloaded once."
            },
            color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        if (s !is com.ltots.app.lyrics.AiSync.Status.DownloadingModel) {
            if (ready) Pill("Remove", false, { com.ltots.app.lyrics.AiSync.removeModel(context) })
            else Pill("Download", true, { scope.launch { com.ltots.app.lyrics.AiSync.downloadModel(context) } })
        }
    }
}

// ---- small parts ---------------------------------------------------------------------------

@Composable
private fun CardHeader(title: String, count: String, onImport: () -> Unit) {
    val pal = LocalPalette.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(title, Modifier.weight(1f))
        Text(count, color = pal.textFaint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 8.dp, bottom = 4.dp))
        Row(
            Modifier.clip(RoundedCornerShape(50)).border(1.dp, pal.line, RoundedCornerShape(50))
                .clickable(onClick = onImport).padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.FileDownload, null, tint = pal.text, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Import", color = pal.text, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** A profile in a list: tap to open what it holds and what you can do with it. */
@Composable
private fun ProfileCardRow(
    name: String,
    status: String,
    inUse: Boolean,
    open: Boolean,
    onToggle: () -> Unit,
    leading: @Composable () -> Unit,
    details: @Composable () -> Unit,
) {
    val pal = LocalPalette.current
    Column(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(16.dp))
            .background(if (inUse) pal.accent.copy(alpha = 0.12f) else if (open) pal.text.copy(alpha = 0.05f) else Color.Transparent)
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading()
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(name, color = if (inUse) pal.accent else pal.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status, color = pal.textFaint, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Close $name" else "Open $name", tint = pal.textDim)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) { details() }
        }
    }
}

@Composable
private fun ValueRow(label: String, value: String, swatch: Color? = null) {
    val pal = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = pal.textDim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(84.dp))
        if (swatch != null) {
            Box(Modifier.padding(top = 2.dp, end = 6.dp).size(12.dp).clip(CircleShape).background(swatch))
        }
        Text(value, color = pal.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun AddRow(label: String, onClick: () -> Unit) {
    val pal = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(36.dp).clip(CircleShape).border(1.5.dp, pal.accent, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Add, null, tint = pal.accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(label, color = pal.accent, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun SmallAction(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    val pal = LocalPalette.current
    androidx.compose.material3.IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(icon, description, tint = pal.textDim, modifier = Modifier.size(20.dp))
    }
}

/** Offer to continue songs from YouTube in LToTS (needs notification access to see them). */
@Composable
private fun YouTubeSwitchSetting() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val watch = com.ltots.app.watch.YouTubeWatch
    var on by remember { mutableStateOf(watch.enabled(context)) }
    var access by remember { mutableStateOf(watch.hasAccess(context)) }
    // Coming back from Android's settings page: look again.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) access = watch.hasAccess(context)
        }
        lifecycle.lifecycle.addObserver(obs)
        onDispose { lifecycle.lifecycle.removeObserver(obs) }
    }
    SwitchRow(
        "Continue YouTube songs in LToTS", on && access,
        { want ->
            on = want
            watch.setEnabled(context, want)
            if (want && !access) watch.openAccessSettings(context)
        },
        sub = "When a song plays in YouTube for a few seconds, LToTS offers to download it and carry on from the same moment " +
            "— then it can follow you between phones and play in your room. " +
            (if (access) "" else "Needs notification access (Android's only way to see what other apps play): turning this on opens that page."),
    )
}
