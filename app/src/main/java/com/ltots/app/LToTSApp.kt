package com.ltots.app

import android.app.Application
import android.content.Context
import androidx.media3.common.util.UnstableApi
import com.ltots.app.audio.AudioEngine
import com.ltots.app.data.Store
import com.ltots.app.ui.theme.ThemeState

@UnstableApi
open class LToTSApp : Application(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().setMinimumLoggingLevel(android.util.Log.WARN).build()

    /**
     * Runs for every start of a process, most of them without a screen: the headphones' play
     * button, the sleep timer's alarm, a background job, notification access. So only what that
     * process can't do without; everything else waits for whoever needs it ([ensureUiInitialized],
     * [ensureLibraryInitialized], DownloadManager.ensureInit). Nothing here may start a service:
     * Android refuses that from the background.
     */
    override fun onCreate() {
        super.onCreate()
        // The crash report screen runs in its own small process: nothing else starts there.
        if (CrashReport.isCrashProcess(this)) return
        CrashReport.install(this)
        Store.init(this)
        // Screen on/off and charging, for everything that saves battery with the screen off.
        runCatching { com.ltots.app.playback.ScreenState.init(this) }
        if (isPlaybackProcess(this)) {
            // The music's own process: the player and nothing else.
            runCatching { com.ltots.app.audio.PowerStats.init(this) }
            AudioEngine.init(this)
            return
        }
        // Once, for phones that had LToTS before the battery-first defaults: before anything reads them.
        com.ltots.app.data.PowerMigration.runOnce(this)
        // The screen's process only mirrors the player (in the desktop tests it's both).
        AudioEngine.init(this, remote = AppProcess.remoteAudio)
        if (AudioEngine.remote) com.ltots.app.playback.PlaybackBridge.startClient(this)
    }

    companion object {
        private var uiReady = false
        private var libraryReady = false

        /** Whether this is `:playback`, the small process the music plays in (see [AppProcess]). */
        @Suppress("UNUSED_PARAMETER")
        fun isPlaybackProcess(context: Context): Boolean = AppProcess.isPlayback

        /**
         * What working on the songs needs (waveforms, beats, lyrics and the AI models that help
         * with them): the screen, and the background jobs. Does its work once.
         */
        @Synchronized
        fun ensureLibraryInitialized(context: Context) {
            if (libraryReady || AppProcess.isPlayback) return
            libraryReady = true
            val app = context.applicationContext
            com.ltots.app.audio.WaveIndex.init(app)
            com.ltots.app.audio.SpectrumIndex.init(app)
            com.ltots.app.audio.BeatIndex.init(app)
            com.ltots.app.lyrics.Lyrics.init(app)
            com.ltots.app.lyrics.AiSync.init(app)
            com.ltots.app.identify.SongFinder.init(app)
        }

        /** Everything the screen needs, before it's first drawn (MainActivity). Does its work once. */
        @Synchronized
        fun ensureUiInitialized(context: Context) {
            if (uiReady || AppProcess.isPlayback) return
            uiReady = true
            val app = context.applicationContext
            com.ltots.app.ui.components.NetImages.init(app)
            com.ltots.app.recs.SongPreview.init(app)
            // A song playing ends a recommendation preview.
            AudioEngine.onPlayingStarted = { com.ltots.app.recs.SongPreview.stop() }
            val pkg = app.packageManager.getPackageInfo(app.packageName, 0)
            ThemeState.init(freshInstall = pkg.firstInstallTime == pkg.lastUpdateTime)
            com.ltots.app.data.EqProfiles.load()
            ensureLibraryInitialized(app)
            runCatching { com.ltots.app.audio.PowerStats.init(app) }
            // Downloads left in the queue carry on from here: LToTS is opening, so Android lets
            // their service start.
            com.ltots.app.download.DownloadManager.init(app)
            com.ltots.app.ui.IconColor.init(app)
            com.ltots.app.watch.YouTubeWatch.syncListener(app)
            // Nothing is prepared for the whole library by itself: that's "Prepare now" in Sound.
            if (android.os.Build.FINGERPRINT != "robolectric") {
                // The history and the listening numbers are read from storage here, in the background,
                // so the first screen that shows them (Home) doesn't stop to read them itself.
                Thread({
                    runCatching { com.ltots.app.data.ListenHistory.ensureLoaded() }
                    com.ltots.app.data.ListenStats.warm()
                }, "ltots-warm").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
            }
        }
    }
}
