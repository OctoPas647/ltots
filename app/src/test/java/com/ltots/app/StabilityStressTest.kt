package com.ltots.app

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
import android.app.AlarmManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.os.PowerManager
import android.os.Process
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.EqDefaults
import com.ltots.app.audio.EqState
import com.ltots.app.crash.CrashLog
import com.ltots.app.crash.ExitScanner
import com.ltots.app.crash.OemBatteryGuide
import com.ltots.app.crash.OemBatteryGuide.Oem
import com.ltots.app.crash.Watchdog
import com.ltots.app.data.AppSettings
import com.ltots.app.data.AppVisibility
import com.ltots.app.data.Effects
import com.ltots.app.data.LocalLibrary
import com.ltots.app.data.SongProfile
import com.ltots.app.data.Store
import com.ltots.app.data.Track
import com.ltots.app.download.DownloadManager
import com.ltots.app.download.DownloadService
import com.ltots.app.download.TrackMeta
import com.ltots.app.playback.PlaybackBridge
import com.ltots.app.playback.PlaybackService
import com.ltots.app.playback.PlayerConnection
import com.ltots.app.playback.ScreenState
import com.ltots.app.playback.SleepTimer
import com.ltots.app.rooms.RoomService
import com.ltots.app.rooms.Rooms
import com.ltots.app.ui.Smoothness
import com.ltots.app.watch.YouTubeListener
import com.ltots.app.watch.YouTubeWatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowMediaSessionManager
import java.io.File
import java.time.Duration

/** Reading other apps' media sessions without notification access. */
@Implements(MediaSessionManager::class)
class NoNotificationAccess : ShadowMediaSessionManager() {
    @Implementation override fun getActiveSessions(notificationListener: ComponentName?): List<MediaController> =
        throw SecurityException("Missing permission to control media.")
}

/**
 * Everything a phone does to a music player that a quiet desktop test doesn't: Android refusing
 * its services, time limits, each maker's battery manager, hours of nothing with the screen off,
 * and a very impatient finger.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], shadows = [EveryWakeLock::class])
class StabilityStressTest {
    private lateinit var app: Application
    private lateinit var rig: ServiceRig

    @Before fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        rig = ServiceRig(app)
        // Every phone gives this one without asking; without it ExoPlayer never holds its wake lock.
        shadowOf(app).grantPermissions(android.Manifest.permission.WAKE_LOCK)
        rig.forgetSaved()
        CrashReport.clearUi()
        CrashLog.deleteAll(app)
        EveryWakeLock.taken.clear()
    }

    @After fun tearDown() {
        PlayerConnection.disconnect()
        rig.destroy()
        SleepTimer.cancel()
        AudioEngine.updateSettings { AppSettings() }
        AudioEngine.setAppInFront(false)
        RoomService.stop(app)
        ScreenState.setScreenOnForTest(true)
        CrashReport.inFront = false
        AppVisibility.set(false)
        idle()
        assertTrue("nothing crashed", CrashLog.list(app).isEmpty())
    }

    /**
     * The song is there. Songs load in real time while the clock here is simulated: one that turned
     * up after the clock was moved on would count as news, and the grace after a pause starts over.
     * (The player also needs that clock to get there: a little at a time, far less than the grace.)
     */
    private fun loaded() {
        waitFor("the song has loaded, not ${rig.player.playbackState}") { idle(20); rig.player.playbackState == Player.STATE_READY }
        idle()
    }

    /** "handled in …" steps of the next crash report that name [where]. */
    private fun handled(where: String) = CrashReport.uiSection().lines().filter { "handled in $where" in it }

    // ============================================================================================
    // Android says no

    private val refusals = listOf<() -> RuntimeException>(::notAllowed) + { SecurityException("Not allowed to start service Intent: process is bad") }

    /** Music goes on without the foreground; LToTS doesn't crash, and the next report says so. */
    private fun playRefused(prepare: (PlaybackService) -> Unit): List<String> {
        CrashReport.clearUi()
        val s = rig.start()
        prepare(s)
        s.addSession(s.session!!)
        idle()
        rig.play()
        idle(1_000)
        assertTrue("the music plays on", rig.player.playWhenReady)
        assertFalse("not in the foreground", shadowOf(s).isStoppedBySelf)
        rig.player.pause()
        loaded()
        idle(PlaybackService.PAUSE_GRACE_MS + 1_000)
        assertEquals(Player.STATE_IDLE, rig.player.playbackState)
        assertNotNull("and nothing is lost", rig.saved())
        rig.destroy()
        return handled("PlaybackService.startForeground")
    }

    @Test fun playbackWithoutTheForeground() {
        val refused = playRefused { shadowOf(it).setThrowInStartForeground(notAllowed()) }
        assertTrue(CrashReport.uiSection(), refused.isNotEmpty())
    }

    /** Media3 starts its own service first: a phone may refuse that already, each in its own way. */
    @Test fun playbackServiceMayNotEvenBeStarted() {
        for (why in refusals) {
            var asked = { 0 }
            val refused = playRefused { s ->
                val base = RefusingContext(s.baseContext, why)
                setPrivate(s, "mBase", base, ContextWrapper::class.java)
                asked = { base.asked }
            }
            assertTrue("it was tried", asked() > 0)
            assertTrue("${why()}: ${CrashReport.uiSection()}", refused.isNotEmpty())
        }
    }

    @Test fun roomsWithoutTheForeground() {
        for (why in refusals) {
            CrashReport.clearUi()
            RoomService.start(RefusingContext(app, why))
            assertEquals(1, handled("RoomService.start:").size)
            // Started, but not let into the foreground: it tries what's left, then stops itself.
            val c = Robolectric.buildService(RoomService::class.java).create()
            shadowOf(c.get()).setThrowInStartForeground(why())
            c.startCommand(0, 1)
            assertEquals(1, handled("RoomService.startForeground:").size)
            assertEquals(1, handled("RoomService.startForeground (media)").size)
            assertTrue(shadowOf(c.get()).isStoppedBySelf)
            RoomService.setActivePlayback(app, true)
            RoomService.setActivePlayback(app, false)
            c.destroy()
            RoomService.stop(app)
            assertTrue(EveryWakeLock.held.isEmpty())
        }
    }

    @Test fun downloadsWithoutTheForeground() {
        DownloadManager.ensureInit(app)
        try {
            for ((i, why) in refusals.withIndex()) {
                CrashReport.clearUi()
                // From the background, as "Download & switch" on the YouTube notification does.
                val refusing = RefusingContext(app, why)
                setPrivate(DownloadManager, "app", refusing)
                assertEquals(1, DownloadManager.enqueue(listOf(TrackMeta(videoId = "abcdefghij$i", title = "Song $i", artist = "Artist")), anyway = true))
                assertTrue(refusing.asked > 0)
                assertTrue(CrashReport.uiSection(), handled("DownloadManager.startService").isNotEmpty())
                assertTrue("still in the queue", DownloadManager.tasks.value.any { it.meta.videoId == "abcdefghij$i" })
                DownloadManager.cancelAll()

                val c = Robolectric.buildService(DownloadService::class.java).create()
                shadowOf(c.get()).setThrowInStartForeground(why())
                c.startCommand(0, 1)
                assertEquals(1, handled("DownloadService.startForeground").size)
                assertTrue(shadowOf(c.get()).isStoppedBySelf)
                c.destroy()
            }
        } finally {
            setPrivate(DownloadManager, "app", app)
            DownloadManager.cancelAll()
            DownloadManager.flush()
        }
    }

    /** YouTube plays [title]; LToTS's notification offers to take over. */
    private fun youTubePlays(title: String) {
        YouTubeWatch.setEnabled(app, true) // "Continue YouTube songs" is off by default
        val platform = android.media.session.MediaSession(app, "yt")
        val c = MediaController(app, platform.sessionToken)
        shadowOf(c).setPackageName("com.google.android.youtube")
        shadowOf(c).setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, "Artist")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180_000).build()
        )
        shadowOf(c).setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 1_000, 1f).build())
        YouTubeWatch.onSessions(app, listOf(c))
        idle(9_000)
    }

    /** The song goes over from YouTube with LToTS in the background: Android refuses the foreground. */
    @Test fun takingOverFromYouTubeInTheBackground() {
        val song = rig.songs(1).single()
        LocalLibrary::class.java.getDeclaredField("cache").apply { isAccessible = true }.set(
            LocalLibrary, listOf(Track(7L, song.localConfiguration!!.uri, "Night Drive", "Artist", "", -1L, 180_000, null, null, null)),
        )
        val s = rig.start()
        shadowOf(s).setThrowInStartForeground(notAllowed())
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java), s.onBind(Intent(MediaSessionService.SERVICE_INTERFACE)),
        )
        youTubePlays("Night Drive")
        val note = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single { it.actions?.size == 2 }
        YouTubeWatch.onAction(app, shadowOf(note.actions[0].actionIntent).savedIntent.action)
        waitFor("it plays in LToTS") { rig.player.mediaItemCount == 1 && rig.player.playWhenReady }
        waitFor("the refusal is noted") { handled("PlaybackService.startForeground").isNotEmpty() }
        assertEquals("nothing went wrong in between", emptyList<String>(), handled("YouTube switch"))
        YouTubeWatch.onSessions(app, emptyList())
        idle()
    }

    @Config(shadows = [EveryWakeLock::class, NoNotificationAccess::class])
    @Test fun youTubeWithoutNotificationAccess() {
        val c = Robolectric.buildService(YouTubeListener::class.java).create()
        c.get().onListenerConnected()
        assertEquals(CrashReport.uiSection(), 1, handled("YouTubeListener: SecurityException").size)
        c.get().onListenerDisconnected()
        idle()
        c.destroy()
    }

    // ============================================================================================
    // Android 15's time limits

    @Test fun theDownloadServicesTimeIsUp() {
        DownloadManager.ensureInit(app)
        val c = Robolectric.buildService(DownloadService::class.java).create().startCommand(0, 1)
        assertFalse(shadowOf(c.get()).isStoppedBySelf)
        c.get().onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        // Before returning: Android only gives it a few seconds.
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        assertTrue(shadowOf(c.get()).isForegroundStopped)
        assertTrue("time limit for background downloads" in CrashReport.uiSection())
        c.destroy()
        idle(5_000)
    }

    @Test fun theRoomServicesTimeIsUp() {
        RoomService.start(app)
        val c = Robolectric.buildService(RoomService::class.java).create().startCommand(0, 1)
        RoomService.setActivePlayback(app, true)
        assertEquals(1, EveryWakeLock.held.size)
        c.get().onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        assertTrue(shadowOf(c.get()).isForegroundStopped)
        assertTrue("the phone may sleep", EveryWakeLock.held.isEmpty())
        assertFalse(RoomService.holdsLocks)
        assertTrue("time limit for the service" in CrashReport.uiSection())
        // Not kept awake again by a room that's still winding down.
        RoomService.setActivePlayback(app, true)
        assertTrue(EveryWakeLock.held.isEmpty())
        c.destroy()
        waitFor("the room is left") { Rooms.ui.value.role != Rooms.Role.MAIN }
    }

    // ============================================================================================
    // Each maker's phone

    private class Phone(val maker: String, val brand: String, val model: String, val oem: Oem, val step: String, val page: String?, val effects: Effects = Effects.FULL)

    private val phones = listOf(
        Phone("Xiaomi", "Xiaomi", "25128PNA1G", Oem.XIAOMI, "Autostart", "com.miui.powerkeeper"),
        Phone("Xiaomi", "POCO", "24069PC21G", Oem.XIAOMI, "No restrictions", "com.miui.powerkeeper"),
        Phone("samsung", "samsung", "SM-S938B", Oem.SAMSUNG, "Never auto sleeping", "com.samsung.android.lool", Effects.BALANCED),
        Phone("OnePlus", "OnePlus", "CPH2653", Oem.OPPO, "Allow background activity", "com.coloros.safecenter"),
        Phone("OPPO", "OPPO", "CPH2659", Oem.OPPO, "Allow auto launch", "com.coloros.safecenter"),
        Phone("vivo", "vivo", "V2413", Oem.VIVO, "Background power consumption", "com.vivo.permissionmanager"),
        Phone("Google", "google", "Pixel 10 Pro", Oem.GENERIC, "Unrestricted", null),
    )

    private fun becomes(p: Phone) {
        ShadowBuild.setManufacturer(p.maker)
        ShadowBuild.setBrand(p.brand)
        ShadowBuild.setModel(p.model)
    }

    @Test fun batterySettingsOnEveryMakersPhone() {
        shadowOf(app).checkActivities(true)
        val pm = shadowOf(app.packageManager)
        for (p in phones) {
            becomes(p)
            assertEquals(p.model, p.oem, OemBatteryGuide.detect())
            val guide = OemBatteryGuide.guide()
            assertTrue("${p.model}: ${guide.steps}", guide.steps.any { p.step in it })
            val pages = OemBatteryGuide.intents(app)
            assertEquals(p.model, p.page, pages.first().component?.packageName)
            assertTrue("opened from outside an activity", pages.all { it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0 })
            // None of its pages is there (another version of the maker's Android): no crash.
            assertFalse(p.model, OemBatteryGuide.open(app))
            val own = pages.firstNotNullOfOrNull { it.component } ?: continue
            pm.addActivityIfNotPresent(own)
            assertTrue(OemBatteryGuide.open(app))
            assertEquals(own, shadowOf(app).nextStartedActivity.component)
            pm.removeActivity(own)
        }
    }

    @Test fun effectsStartRightOnEveryMakersPhone() {
        val marker = File(Store.rootDir, "smoothness_samsung")
        fun fresh() {
            marker.delete()
            Smoothness.recheck()
            Store.flush()
            setPrivate(Smoothness, "loaded", false)
        }
        for (p in phones) {
            becomes(p)
            fresh()
            Smoothness.init()
            assertEquals(p.model, p.effects, Smoothness.auto.value)
        }
        fresh()
        Smoothness.init()
    }

    /** Every maker's task killer leaves records of all of LToTS's processes: only the music's matters. */
    @Test fun whatTheMakersTaskKillerEnded() {
        val am = shadowOf(app.getSystemService(ActivityManager::class.java))
        val pkg = app.packageName
        var at = System.currentTimeMillis() - 3_600_000
        for (p in phones) {
            becomes(p)
            CrashLog.deleteAll(app)
            for (process in listOf(pkg, "$pkg:crash", "$pkg:sandboxed", "$pkg.other:playback", "$pkg:playback")) {
                at += 60_000
                am.addApplicationExitInfo(
                    ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setImportance(IMPORTANCE_FOREGROUND_SERVICE)
                        .setReason(ApplicationExitInfo.REASON_USER_REQUESTED).setTimestamp(at).setDescription("OneKeyClean")
                        .setProcessStateSummary("playing=true screen=off".toByteArray()).build()
                )
            }
            val found = ExitScanner.scan(app, null)
            assertEquals(p.model, 1, found.size)
            val text = found[0].file.readText()
            assertTrue(text, "Process: the music player (:playback)" in text && "Phone: ${p.maker} ${p.model}" in text)
            assertTrue(ExitScanner.suggestReliability(app))
            ExitScanner.dismissReliability(app)
        }
        CrashLog.deleteAll(app)
    }

    // ============================================================================================
    // Nothing plays, the screen is off

    /** Waiting with no time limit: a sleep or a timed wait would be TIMED_WAITING. */
    private fun asleep(name: String): Boolean {
        val all = Thread.getAllStackTraces().keys.filter { it.name == name }
        return all.isNotEmpty() && all.all { it.state == Thread.State.WAITING }
    }

    @Test fun nothingRunsWithTheScreenOffAndNothingPlaying() {
        // The screen goes off first: to a freeze watch that's awake, a test skipping ahead 45 s
        // looks exactly like a frozen app.
        AppVisibility.set(true)
        AppVisibility.set(false)
        ScreenState.setScreenOnForTest(false)
        Watchdog.start(app)
        try {
            waitFor("the freeze watch rests") { asleep(Watchdog.THREAD) }
            idleWithTheScreenOff()
        } finally {
            // Not left behind for the other tests, for the same reason.
            for (t in Thread.getAllStackTraces().keys) if (t.name == Watchdog.THREAD) { t.interrupt(); t.join(2_000) }
            setPrivate(Watchdog, "started", false)
        }
    }

    private fun idleWithTheScreenOff() {
        val s = rig.start()
        rig.play()
        waitFor("the player keeps the phone awake while it plays") { EveryWakeLock.taken.isNotEmpty() }
        // Each of the short, bounded locks, on top of the player's own.
        AudioEngine.updateSettings { it.copy(sleepFade = true, sleepFadeSeconds = 5) }
        SleepTimer.start(app, 1)
        SleepTimer.cancel()
        assertTrue("alarm gone with its timer", shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
        rig.player.pause()
        idle(PlaybackService.PAUSE_GRACE_MS + 1_000)
        assertTrue(shadowOf(s).isStoppedBySelf)

        waitFor("every wake lock is let go: ${EveryWakeLock.held}") { EveryWakeLock.held.isEmpty() }
        waitFor("the freeze watch sleeps") { asleep(Watchdog.THREAD) }
        waitFor("the crash trail sleeps") { asleep(CrashReport.SAVER_THREAD) }
        val asked = Watchdog.asked
        val saves = CrashReport.saves
        val encoded = PlaybackBridge.encoded
        // An hour on the phone's clock, and long enough on this computer's to catch a thread that ticks.
        idle(3_600_000)
        Thread.sleep(2_500)
        assertEquals("freeze watch", asked, Watchdog.asked)
        assertEquals("crash trail", saves, CrashReport.saves)
        assertEquals("nothing worked out for a screen", encoded, PlaybackBridge.encoded)
        assertTrue(asleep(Watchdog.THREAD) && asleep(CrashReport.SAVER_THREAD))
        assertTrue(EveryWakeLock.held.isEmpty())
        assertFalse(AppVisibility.foreground.value)
        assertEquals("nothing waits its turn on the main thread", Duration.ZERO, shadowOf(Looper.getMainLooper()).nextScheduledTaskTime)
        rig.destroy()
        assertTrue(EveryWakeLock.held.isEmpty())
    }

    /** The check above would notice: a fade holds a lock, and it's gone once the fade is over. */
    @Test fun theFadesLockEndsWithIt() {
        rig.start()
        rig.play()
        AudioEngine.updateSettings { it.copy(sleepFade = true, sleepFadeSeconds = 60, sleepFinishSong = false) }
        // (isPlaying needs a player that's ready, and that needs the phone's clock to move: on a busy
        // computer the player looks before the song is there, and looks again only "10 ms" later.)
        loaded()
        assertTrue(rig.player.isPlaying)
        SleepTimer.start(app, 1)
        SleepTimer.onDue()
        assertEquals(1, EveryWakeLock.held.count { (org.robolectric.shadow.api.Shadow.extract(it) as EveryWakeLock).tag == "LToTS:sleep-fade" })
        SleepTimer.cancel()
        assertFalse(EveryWakeLock.held.any { (org.robolectric.shadow.api.Shadow.extract(it) as EveryWakeLock).tag == "LToTS:sleep-fade" })
    }

    /** "Fade out doesn't work": the volume goes down all the way, the music stops, and the next play is at full volume. */
    @Test fun theSleepTimerFadesOutAndStops() {
        rig.start()
        rig.play()
        AudioEngine.updateSettings { it.copy(sleepFade = true, sleepFadeSeconds = 60, sleepFinishSong = false) }
        loaded()
        // (A minute's timer with a minute's fade: it begins at once.)
        SleepTimer.start(app, 1)
        SleepTimer.onDue()
        assertTrue(SleepTimer.state.value!!.fading)
        val heard = ArrayList<Float>()
        while (SleepTimer.state.value != null && heard.size < 80) { idle(1_000); heard += rig.player.volume }
        assertNull("over", SleepTimer.state.value)
        assertFalse("stopped", rig.player.playWhenReady)
        val fade = heard.dropLast(1).filter { it < 1f }
        assertTrue("a minute of it: $heard", fade.size in 50..62)
        assertTrue("always downwards: $heard", fade.zipWithNext().all { (x, y) -> y <= x })
        assertTrue("nearly silent at the end: $heard", fade.last() < 0.01f)
        assertEquals("ready for the next time", 1f, rig.player.volume, 0f)
    }

    // ============================================================================================
    // A very impatient finger

    private val screen = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.ltots.app", 1, Process.myUid(), 1, 1, true, Bundle().apply { putBoolean(PlaybackBridge.HINT_SCREEN, true) }, true,
    )

    private fun parcelled(b: Bundle): Bundle {
        val p = Parcel.obtain()
        try {
            p.writeBundle(b)
            p.setDataPosition(0)
            return p.readBundle(javaClass.classLoader)!!.apply { size() }
        } finally {
            p.recycle()
        }
    }

    /** What the screen shows of the playing song. */
    private data class Shown(val profile: SongProfile?, val eq: EqState, val cents: Int, val speed: Float, val tape: Boolean)

    private fun shown() = with(AudioEngine) { Shown(songProfile.value, defaultEq.value, pitchCents.value, speed.value, tape.value) }
    private fun show(s: Shown) = AudioEngine.mirror("song:1", s.profile, s.eq, s.cents, s.speed, s.tape)
    private fun <T> asScreen(f: () -> T): T { AudioEngine.remote = true; try { return f() } finally { AudioEngine.remote = false } }

    /**
     * Sliders dragged as fast as they go, with the player's answers coming late and in pieces.
     * Both processes are played on the one engine there is here: [shown] and [show] swap between
     * what each of them has.
     */
    @Test fun burstsOfEditsNeverGoBackwards() {
        val sent = ArrayList<Bundle>()
        val commands = ArrayDeque<Bundle>()
        val host = PlaybackBridge.Publisher(app) { _, b -> sent += parcelled(b) }
        val bands = EqDefaults.tenBand()
        AudioEngine.mirror("song:1", null, EqState(), 0, 1f, false)
        val state = parcelled(host.snapshot())
        host.connected(screen)
        asScreen { PlaybackBridge.connected(state) { commands += parcelled(it) } }

        var onScreen = shown()
        var atPlayer = shown()
        var lastSeq = 0L
        var edits = 0
        var late = 0
        val random = java.util.Random(6)
        try {
            repeat(60) { round ->
                // The finger moves...
                show(onScreen)
                asScreen {
                    repeat(1 + random.nextInt(12)) {
                        edits++
                        when (random.nextInt(4)) {
                            0 -> AudioEngine.setPitch(random.nextInt(2401) - 1200)
                            1 -> { AudioEngine.previewSpeed(0.5f + random.nextInt(150) / 100f); AudioEngine.commit() }
                            2 -> AudioEngine.updateEq { EqState(enabled = true, preampDb = -random.nextInt(120) / 10f, bands = bands.map { it.copy(gainDb = random.nextInt(24) - 12f) }) }
                            else -> AudioEngine.updateSettings { it.copy(sleepMinutes = 5 + random.nextInt(100)) }
                        }
                    }
                    idle()
                }
                onScreen = shown()
                // ...and only some of it has reached the player when it answers.
                val part = if (round == 59) commands.size else random.nextInt(commands.size + 1)
                show(atPlayer)
                repeat(part) {
                    val b = commands.removeFirst()
                    val seq = b.getLong("seq")
                    if (b.getString("op") != "HELLO") {
                        assertTrue("numbers only go up: $seq after $lastSeq", seq > lastSeq)
                        lastSeq = seq
                    }
                    host.handle(screen, b)
                }
                idle()
                atPlayer = shown()
                show(onScreen)
                val before = shown()
                val behind = commands.isNotEmpty()
                asScreen { sent.forEach { PlaybackBridge.received(it) } }
                sent.clear()
                if (behind) {
                    late++
                    assertEquals("round $round: an old answer moved the slider", before, shown())
                }
                onScreen = shown()
            }
            assertTrue("$edits edits, $late late answers", edits > 200 && late > 20)
            assertTrue(commands.isEmpty())
            // Everything has arrived: both agree, and so does what the audio thread uses.
            fun Shown.sound() = copy(profile = profile?.copy(eq = profile.eq?.let { e -> e.copy(bands = e.bands.map { it.copy(id = 0) }) }), eq = eq.copy(bands = eq.bands.map { it.copy(id = 0) }))
            assertEquals(atPlayer.sound(), onScreen.sound())
            assertEquals(onScreen.cents, Store.peekProfile("song:1")?.pitchCents ?: 0)
            assertEquals("no failed command: ${CrashReport.uiSection()}", emptyList<String>(), handled("PlaybackBridge"))
        } finally {
            AudioEngine.remote = false
            host.close()
            PlaybackBridge.resetClientForTest()
            AudioEngine.mirror(null, null, EqState(), 0, 1f, false)
        }
    }

    @Test fun theScreenGoesOnAndOffAllTheTime() {
        rig.start()
        rig.play()
        AppVisibility.set(true)
        repeat(250) { i ->
            val on = i % 2 == 1
            ScreenState.setScreenOnForTest(on)
            assertEquals("seen only with the screen on", on, AppVisibility.foreground.value)
            if (i % 10 == 0) idle()
        }
        idle()
        assertTrue(ScreenState.screenOn.value)
        assertTrue("still playing", rig.player.playWhenReady)
        // One more round with LToTS closed: nothing of it is visible, whatever the screen does.
        AppVisibility.set(false)
        repeat(50) { ScreenState.setScreenOnForTest(it % 2 == 1); assertFalse(AppVisibility.foreground.value) }
        idle()
        assertEquals(emptyList<String>(), CrashReport.uiSection().lines().filter { "handled in" in it })
    }

    @Test fun pausingAndSeekingLikeMad() {
        val s = rig.start()
        rig.play()
        repeat(300) { i ->
            when (i % 6) {
                0, 3 -> rig.player.pause()
                1, 4 -> rig.player.play()
                2 -> rig.player.seekTo(i % 3, (i * 37L) % 2_000)
                else -> rig.player.seekToNextMediaItem()
            }
            if (i % 7 == 0) idle()
        }
        rig.player.pause()
        rig.player.seekTo(1, 1_234)
        idle()
        val saved = rig.saved()!!
        assertEquals("the last place, not one of the 300 before it", 1, saved.currentIndex)
        assertEquals(1_234L, saved.positionMs)
        assertEquals(3, saved.items.size)
        assertFalse(rig.player.playWhenReady)
        assertNull(rig.player.playerError)
        assertFalse("the grace starts at the last pause", shadowOf(s).isStoppedBySelf)
        loaded()
        idle(PlaybackService.PAUSE_GRACE_MS + 1_000)
        assertTrue(shadowOf(s).isStoppedBySelf)
        waitFor("no lock is left over") { EveryWakeLock.held.isEmpty() }
    }
}
