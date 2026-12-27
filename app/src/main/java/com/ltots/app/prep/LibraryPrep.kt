package com.ltots.app.prep

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ltots.app.LToTSApp
import com.ltots.app.audio.WaveIndex
import com.ltots.app.data.LocalLibrary
import com.ltots.app.data.Track
import com.ltots.app.audio.AudioEngine
import com.ltots.app.lyrics.AiSync
import com.ltots.app.lyrics.LrcLib
import com.ltots.app.lyrics.Lyrics
import com.ltots.app.lyrics.SongQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Prepares the whole library in one go, when the user asks for it and never by itself:
 *  - "Prepare now" (Sound): **waveforms** for every song (with Move with the beat on, **beats** too)
 *    and **lyrics**;
 *  - "Listen now" (Library): **moods**, by the on-device mood model once it's downloaded.
 * The playing song never waits for this: its wave and lyrics are fetched on the spot.
 */
object LibraryPrep {
    private const val WAVES = "prep-waves"
    private const val LYRICS = "prep-lyrics"
    private const val MOODS = "prep-moods"

    private fun wm(context: Context) = runCatching { WorkManager.getInstance(context.applicationContext) }.getOrNull()

    private val chargingConstraints = Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build()

    /**
     * Versions before the battery-first defaults had these run by themselves, some of them daily.
     * They're still on Android's list after an update: this takes them off it, for good.
     */
    fun cancelScheduled(context: Context) {
        val wm = wm(context) ?: return
        for (name in listOf(WAVES, "$WAVES-daily", LYRICS, "$LYRICS-daily", "prep-melody-charts", "$MOODS-daily")) wm.cancelUniqueWork(name)
    }

    /** Listens to the library's moods: now, or (when [onlyCharging]) next time the phone charges. */
    fun runMoods(context: Context, onlyCharging: Boolean = false) {
        val wm = wm(context) ?: return
        val req = OneTimeWorkRequestBuilder<MoodWorker>()
        if (onlyCharging) req.setConstraints(chargingConstraints)
        wm.enqueueUniqueWork(MOODS, if (onlyCharging) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, req.build())
    }

    /** The charts' tunes for melody matching (first use): it hears hundreds of previews, so on the charger. */
    fun runMelodyCharts(context: Context) {
        val wm = wm(context) ?: return
        wm.enqueueUniqueWork("prep-melody-charts-now", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<MelodyChartsWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresCharging(true).build()).build())
    }

    /** "Prepare now" in Sound: run both passes right away, without waiting for the charger. */
    fun runNow(context: Context) {
        val wm = wm(context) ?: return
        wm.enqueueUniqueWork(WAVES, ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<WaveWorker>().build())
        wm.enqueueUniqueWork(LYRICS, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<LyricsWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
    }

    /** Whether either pass is running at the moment (for the status line). */
    fun running(context: Context): Flow<Boolean> {
        val wm = wm(context) ?: return kotlinx.coroutines.flow.flowOf(false)
        return wm.getWorkInfosForUniqueWorkFlow(WAVES).map { a -> a.any { it.state == WorkInfo.State.RUNNING } }
    }

    fun hasAudioPermission(context: Context): Boolean {
        val perm = if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun query(t: Track) = SongQuery(
        key = t.profileKey,
        title = t.title,
        artist = t.artist.takeIf { it != Track.UNKNOWN },
        album = t.album.takeIf { it.isNotBlank() && !it.equals("Music", true) },
        durationMs = t.durationMs,
    )
}

class WaveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        LToTSApp.ensureLibraryInitialized(ctx)
        if (!LibraryPrep.hasAudioPermission(ctx)) return Result.success()
        val tracks = LocalLibrary.loadSongs(ctx)
        // Beats only feed the cover's Move with the beat.
        val beats = runCatching { com.ltots.app.data.Store.loadTheme()?.coverBeat }.getOrNull() == true
        var done = 0
        for (t in tracks) {
            if (isStopped) return Result.retry()
            if (!WaveIndex.has(t.uri)) WaveIndex.build(ctx, t.uri, forBackgroundWorker = true)
            // (The classic way: the beat AI only hears songs one at a time, when asked to.)
            if (beats && !com.ltots.app.audio.BeatIndex.has(t.uri)) runCatching { com.ltots.app.audio.BeatIndex.build(ctx, t.uri) }
            // Plain lyrics get timed by the on-device AI too, when it's set up and switched on.
            if (AiSync.modelReady.value && AudioEngine.settings.value.aiLyrics) {
                val doc = Lyrics.saved(t.profileKey) as? com.ltots.app.lyrics.LyricsDoc
                if (doc != null && doc.synced == null && !doc.plain.isNullOrBlank()) runCatching { AiSync.sync(ctx, t.profileKey, t.id, doc, t.durationMs) }
            }
            done++
            if (done % 10 == 0) setProgress(workDataOf("done" to done, "total" to tracks.size))
        }
        // The tunes of the phone's songs, for recognising covers of them (song finder).
        runCatching { com.ltots.app.identify.MelodyIndex.addPhoneSongs(ctx, tracks) { !isStopped } }
        return Result.success()
    }
}

/** The tunes of the most played songs, for recognising covers of them. */
class MelodyChartsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        LToTSApp.ensureLibraryInitialized(applicationContext)
        runCatching { com.ltots.app.identify.MelodyIndex.updateCharts(applicationContext) }
        return Result.success()
    }
}

class LyricsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    // Network and files, song after song: not on the threads meant for calculating.
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { fetchAll() }

    private suspend fun fetchAll(): Result {
        val ctx = applicationContext
        LToTSApp.ensureLibraryInitialized(ctx)
        if (!LibraryPrep.hasAudioPermission(ctx)) return Result.success()
        val tracks = LocalLibrary.loadSongs(ctx)
        var failures = 0
        for (t in tracks) {
            if (isStopped) return Result.retry()
            if (Lyrics.hasLooked(t.profileKey)) continue
            try {
                Lyrics.fetch(LibraryPrep.query(t))
                failures = 0
            } catch (e: LrcLib.NetworkError) {
                // Lost the connection or the service is busy: stop and try again later.
                if (++failures >= 3) return Result.retry()
            }
            delay(250) // be gentle with the free service
        }
        return Result.success()
    }
}

class MoodWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        LToTSApp.ensureLibraryInitialized(ctx)
        if (!LibraryPrep.hasAudioPermission(ctx)) return Result.success()
        if (!com.ltots.app.identify.AiModels.isInstalled(com.ltots.app.identify.AiModels.Model.MOODS)) return Result.success()
        val tracks = LocalLibrary.loadSongs(ctx)
        com.ltots.app.moods.MoodIndex.analyse(ctx, tracks) { !isStopped }
        return if (isStopped) Result.retry() else Result.success()
    }
}
