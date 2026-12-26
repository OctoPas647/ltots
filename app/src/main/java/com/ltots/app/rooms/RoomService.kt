package com.ltots.app.rooms

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import com.ltots.app.MainActivity
import com.ltots.app.R

/**
 * Keeps this phone in the room with the screen off: a notification and, only while music really
 * goes through this phone ([setActivePlayback]), the processor awake (the music has to be
 * written on time) and the Wi-Fi in its fast mode (power saving would hold the clock pings and
 * the music back by up to a tenth of a second). Waiting for a room, or in one that's paused, the
 * phone sleeps as usual.
 */
@UnstableApi
class RoomService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_LEAVE) starting = false
        if (intent?.action == ACTION_LEAVE) {
            Rooms.leave()
            return START_NOT_STICKY
        }
        Rooms.init(this)
        // Started with startForegroundService, this service MUST call startForeground, even if
        // it's about to stop again: Android crashes the whole app otherwise ("did not then call
        // Service.startForeground()"). So: both types, else media playback alone, and only then stop.
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        // With the mic too when allowed (Android only grants it while LToTS is on screen): then
        // the room can listen to the music now and then with the screen off, to keep the speakers
        // lined up. Without it, Android records silence in the background and the check skips.
        val micOk = com.ltots.app.CrashReport.inFront &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        micType = false
        val ok = runCatching {
            if (!micOk) throw IllegalStateException("no mic")
            ServiceCompat.startForeground(this, ID, build(this, Rooms.ui.value), types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            micType = true
        }.recoverCatching { ServiceCompat.startForeground(this, ID, build(this, Rooms.ui.value), types) }
            .recoverCatching { first ->
                com.ltots.app.CrashReport.handled("RoomService.startForeground", first)
                ServiceCompat.startForeground(this, ID, build(this, Rooms.ui.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            }
            .onFailure { com.ltots.app.CrashReport.handled("RoomService.startForeground (media)", it) }
            .isSuccess
        foreground = ok
        if (!ok || !running) {
            // Couldn't go foreground, or the room already ended while this was starting.
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+: the time this kind of service may run is up. It has to stop within seconds, or
     * Android ends the whole app, music included. The room is left; a phone that waits for rooms
     * does so again the next time LToTS opens.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        com.ltots.app.CrashReport.step("rooms: Android's time limit for the service reached")
        releaseLocks()
        foreground = false
        running = false
        Rooms.onServiceTimeout()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        foreground = false
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "rooms"
        private const val ID = 4401
        private const val PAIR_ID = 4402
        private const val ACTION_LEAVE = "com.ltots.app.ROOM_LEAVE"
        @Volatile private var running = false
        /** The service runs with the microphone type: it can record with the screen off. */
        @Volatile var micType = false
            private set
        /** The service has called startForeground (only then may it be stopped from outside). */
        @Volatile private var foreground = false
        /** Asked to start and not yet in onStartCommand. */
        @Volatile private var starting = false
        @Volatile private var lastText = ""

        private var wake: PowerManager.WakeLock? = null
        private var wifi: WifiManager.WifiLock? = null
        private var wifiFast: WifiManager.WifiLock? = null
        private var active = false

        /** Music goes through this phone right now, so it's kept awake with fast Wi-Fi. */
        internal val holdsLocks: Boolean @Synchronized get() = active

        /**
         * Rooms says whether music is going through this phone (sent to the room, or played from
         * it): the processor and Wi-Fi locks are held exactly that long. Cheap to call often.
         */
        @Synchronized
        fun setActivePlayback(context: Context, active: Boolean) {
            if (!active) { releaseLocks(); return }
            if (this.active || !running) return
            this.active = true
            val app = context.applicationContext
            // Each on its own: a phone that refuses one still gets the others.
            wake = runCatching {
                app.getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LToTS:room").apply { setReferenceCounted(false); acquire() }
            }.onFailure { com.ltots.app.CrashReport.handled("RoomService.wake", it) }.getOrNull()
            fun wifiLock(mode: Int, tag: String) = runCatching {
                app.getSystemService(WifiManager::class.java).createWifiLock(mode, tag).apply { setReferenceCounted(false); acquire() }
            }.onFailure { com.ltots.app.CrashReport.handled("RoomService.wifi", it) }.getOrNull()
            @Suppress("DEPRECATION")
            wifi = wifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "LToTS:room")
            wifiFast = wifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "LToTS:room-fast")
        }

        @Synchronized
        private fun releaseLocks() {
            active = false
            runCatching { wake?.release() }
            runCatching { wifi?.release() }
            runCatching { wifiFast?.release() }
            wake = null; wifi = null; wifiFast = null
        }

        private fun channel(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Rooms", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Playing across your phones"
                    setShowBadge(false)
                }
            )
        }

        fun start(context: Context) {
            running = true
            starting = true
            // Android 12+ refuses this from the background. The room then runs without the
            // service for as long as LToTS itself does.
            runCatching { context.startForegroundService(Intent(context, RoomService::class.java)) }
                .onFailure {
                    starting = false
                    com.ltots.app.CrashReport.handled("RoomService.start", it)
                }
        }

        fun stop(context: Context) {
            running = false
            releaseLocks()
            lastText = ""
            // Still starting: stopping now would crash the app (see onStartCommand); the service
            // sees running = false right after its startForeground and stops itself.
            if (starting && !foreground) {
                runCatching { context.getSystemService(NotificationManager::class.java).cancel(PAIR_ID) }
                return
            }
            context.stopService(Intent(context, RoomService::class.java))
            context.getSystemService(NotificationManager::class.java).cancel(PAIR_ID)
        }

        private fun text(ui: Rooms.Ui): Pair<String, String> = when (ui.role) {
            Rooms.Role.MAIN -> "Main of the room · ${if (ui.mode == Rooms.Mode.EARBUDS) "Earbuds" else "Speakers"}" to
                "${(ui.members.size - 1).coerceAtLeast(0)} other phone(s) connected"
            Rooms.Role.NODE -> if (ui.mainName.isNotBlank()) "In ${ui.mainName}'s room" to
                (ui.members.firstOrNull { it.isMe }?.let { m -> if (m.rendering) "Playing here" else "Ready" } ?: "Ready")
            else "Rooms: available" to "Waiting for a room on this Wi-Fi"
            Rooms.Role.OFF -> "Rooms" to ""
        }

        private fun build(context: Context, ui: Rooms.Ui): Notification {
            val (title, body) = text(ui)
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val leave = PendingIntent.getService(
                context, 1, Intent(context, RoomService::class.java).setAction(ACTION_LEAVE), PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_rooms)
                .setContentTitle(title)
                .setContentText(body)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(0, if (ui.role == Rooms.Role.MAIN) "End room" else "Leave", leave)
                .build()
        }

        /** Refreshes the notification when what it says changed. */
        fun update(context: Context, ui: Rooms.Ui) {
            if (!running || ui.role == Rooms.Role.OFF) return
            val (t, b) = text(ui)
            if ("$t|$b" == lastText) return
            lastText = "$t|$b"
            runCatching { context.getSystemService(NotificationManager::class.java).notify(ID, build(context, ui)) }
        }

        /** A phone wants to pair: show the code even if LToTS isn't on screen. */
        fun notifyPairing(context: Context, peer: String, code: String) {
            channel(context)
            val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            runCatching {
                context.getSystemService(NotificationManager::class.java).notify(
                    PAIR_ID,
                    NotificationCompat.Builder(context, CHANNEL)
                        .setSmallIcon(R.drawable.ic_stat_rooms)
                        .setContentTitle("Pair with $peer?")
                        .setContentText("Check that $peer shows the code $code, then confirm in LToTS.")
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .setTimeoutAfter(90_000)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .build(),
                )
            }
        }
    }
}
