package com.ltots.app.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.ltots.app.MainActivity
import com.ltots.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keeps downloads running with the screen off, with a progress notification. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + com.ltots.app.CrashReport.guard("download service"))
    private lateinit var nm: NotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Its notification reads the queue.
        DownloadManager.ensureInit(this)
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Progress of songs being downloaded"
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android can refuse (started from the background, or the daily time allowance for
        // data-sync services is used up on Android 15+): refused here used to crash the app.
        val ok = runCatching { ServiceCompat.startForeground(this, ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
            .onFailure { com.ltots.app.CrashReport.handled("DownloadService.startForeground", it) }
            .isSuccess
        if (!ok) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        scope.launch {
            var idle = 0
            while (true) {
                delay(700)
                if (DownloadManager.hasWork()) {
                    idle = 0
                    // Only when it says something else than before: each one is drawn again by the phone.
                    val now = says()
                    if (now != shown) { shown = now; nm.notify(ID, build(now)) }
                } else if (++idle >= 3) {
                    finish()
                    break
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15+: a data-sync service may run 6 hours a day; when that runs out it must stop
     * within seconds or Android ends the app. Downloads carry on the next time the app is open.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        com.ltots.app.CrashReport.step("downloads: Android's time limit for background downloads reached")
        DownloadManager.flush()
        runCatching { finish() }.onFailure { stopSelf() }
    }

    private fun finish() {
        val done = DownloadManager.tasks.value.count { it.state == TaskState.DONE && System.currentTimeMillis() - it.finishedAt < 3600_000 }
        val failed = DownloadManager.tasks.value.count { it.state == TaskState.FAILED && System.currentTimeMillis() - it.finishedAt < 3600_000 }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (done + failed > 0) {
            nm.notify(
                DONE_ID,
                NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_download)
                    .setContentTitle("Downloads finished")
                    .setContentText(buildString {
                        append("$done saved to Music/LToTS")
                        if (failed > 0) append(" · $failed failed")
                    })
                    .setContentIntent(openApp())
                    .setAutoCancel(true)
                    .build(),
            )
        }
        stopSelf()
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 1, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "DOWNLOADS"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** What the notification says. [percent]: null while there's no telling. */
    private data class Says(val title: String, val text: String, val working: Boolean, val percent: Int?)
    private var shown: Says? = null

    private fun says(): Says {
        val (active, queued, current) = DownloadManager.activeSummary()
        val title = current?.meta?.let { "${it.title} — ${it.artist}" } ?: "Preparing downloads"
        val text = buildString {
            append(current?.state?.label ?: "Waiting")
            if (active > 1) append(" · ${active} at once")
            if (queued > 0) append(" · $queued waiting")
        }
        return Says(title, text, current != null, if (current?.state == TaskState.DOWNLOADING) (current.progress * 100).toInt() else null)
    }

    private fun build(says: Says = says()): Notification {
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(says.title)
            .setContentText(says.text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (says.percent != null) b.setProgress(100, says.percent, false)
        else b.setProgress(0, 0, says.working)
        return b.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 4201
        private const val DONE_ID = 4202
    }
}
