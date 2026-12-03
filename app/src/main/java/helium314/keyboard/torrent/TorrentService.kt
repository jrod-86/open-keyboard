// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.torrent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps Open Torrent downloads running smoothly in the background
 * with live speed/progress notifications and Pause All / Resume All / Stop actions.
 */
class TorrentService : Service() {
    companion object {
        private const val CHANNEL_ID = "open_torrent_downloads"
        private const val NOTIF_ID = 4301
        private const val ACTION_PAUSE_ALL = "helium314.keyboard.torrent.PAUSE_ALL"
        private const val ACTION_RESUME_ALL = "helium314.keyboard.torrent.RESUME_ALL"
        private const val ACTION_STOP = "helium314.keyboard.torrent.STOP"

        fun start(ctx: Context) {
            val i = Intent(ctx, TorrentService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(i)
            } else {
                ctx.startService(i)
            }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, TorrentService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notifJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        TorrentEngine.ensureStarted(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> TorrentEngine.pauseAll()
            ACTION_RESUME_ALL -> TorrentEngine.resumeAll()
            ACTION_STOP -> {
                TorrentEngine.shutdown()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val n = buildNotification()
        val fgOk = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, n)
            }
            true
        }.getOrDefault(false)
        if (!fgOk) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (notifJob == null) {
            notifJob = scope.launch {
                val nm = getSystemService(NotificationManager::class.java)
                var idleTicks = 0
                while (isActive) {
                    val st = TorrentEngine.status.value
                    if (st.activeCount == 0 && st.totalDownloadBps == 0L && !TorrentEngine.uiInForeground) {
                        idleTicks++
                        if (idleTicks >= 20) { // ~30 s idle in background -> stop FGS cleanly so we never hit Android's 6h dataSync limit!
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            return@launch
                        }
                    } else {
                        idleTicks = 0
                    }
                    nm?.notify(NOTIF_ID, buildNotification())
                    delay(1500L)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        notifJob?.cancel()
        notifJob = null
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Open Torrent Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "Live BitTorrent download progress & speed"
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun buildNotification(): Notification {
        val st = TorrentEngine.status.value
        val settings = TorrentPrefs.load(this)
        val openPi = PendingIntent.getActivity(
            this, 0,
            Intent(this, OpenTorrentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pausePi = PendingIntent.getService(
            this, 1,
            Intent(this, TorrentService::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val resumePi = PendingIntent.getService(
            this, 2,
            Intent(this, TorrentService::class.java).setAction(ACTION_RESUME_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPi = PendingIntent.getService(
            this, 3,
            Intent(this, TorrentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val dl = TorrentEngine.formatSpeed(st.totalDownloadBps, settings.speedUnitsMbps)
        val ul = TorrentEngine.formatSpeed(st.totalUploadBps, settings.speedUnitsMbps)
        val title = st.guardPauseReason ?: if (st.activeCount > 0) {
            "Open Torrent · ${st.activeCount} downloading"
        } else {
            "Open Torrent · Ready"
        }
        val text = "↓ $dl   ↑ $ul"

        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return b
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "Pause", pausePi).build())
            .addAction(Notification.Action.Builder(null, "Resume", resumePi).build())
            .addAction(Notification.Action.Builder(null, "Stop", stopPi).build())
            .build()
    }
}

/**
 * Resumes unfinished downloads on phone boot when the user enabled "Autostart" in Settings.
 */
class TorrentBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (TorrentPrefs.load(context).autostart) {
            TorrentService.start(context)
        }
    }
}
