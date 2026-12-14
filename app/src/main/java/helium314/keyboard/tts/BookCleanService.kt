// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import helium314.keyboard.latin.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Open Read (test 458, Jarrod): Overnight & Background Book Cleanup Foreground Service.
 *
 * Uses `foregroundServiceType="specialUse"` (no Android 15+ 6-hour dataSync limit) with a
 * partial wake lock so queued rough scanned books get cleaned chunk-by-chunk overnight with
 * the screen off, saving progress after every single chunk.
 */
class BookCleanService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var workerJob: Job? = null
    @Volatile private var cancelRequested = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> {
                cancelRequested = true
                workerJob?.cancel()
                BookCleaner.updateRuntime(this, running = false, clearActive = true, statusMessage = "Paused — progress saved")
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                val fromSchedule = intent?.getBooleanExtra(EXTRA_FROM_SCHEDULE, false) == true
                if (fromSchedule) {
                    BookCleaner.clearSchedule(this)
                }
                val st = BookCleaner.load(this)
                if (fromSchedule && st.onlyWhileCharging && !isCharging()) {
                    postInfoNotification(
                        "Overnight book cleanup waiting for charger",
                        "Plug in your phone or open Open Read to tap Start Now (your queue is saved).",
                    )
                    BookCleaner.updateRuntime(
                        this,
                        running = false,
                        clearActive = true,
                        statusMessage = "Skipped overnight run (not charging) — tap Start Now anytime",
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat(buildProgressNotification("Preparing book cleanup…", "Loading queue", 0, 0))
                if (workerJob?.isActive != true) {
                    cancelRequested = false
                    acquireWakeLock()
                    workerJob = scope.launch { runQueueLoop() }
                }
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun runQueueLoop() {
        var cleanedBooksCount = 0
        try {
            BookCleaner.updateRuntime(this, running = true, statusMessage = "Starting cleanup queue…")
            while (!cancelRequested) {
                val state = BookCleaner.load(this)
                val next = state.items.firstOrNull {
                    it.status == BookCleaner.Status.QUEUED || it.status == BookCleaner.Status.PAUSED
                } ?: break

                val remaining = state.items.count {
                    it.status == BookCleaner.Status.QUEUED || it.status == BookCleaner.Status.PAUSED || it.status == BookCleaner.Status.CLEANING
                }
                BookCleaner.updateRuntime(
                    this,
                    running = true,
                    activeBookId = next.bookId,
                    statusMessage = "Cleaning \"${next.bookTitle}\"…",
                )
                notifyProgress(
                    title = "Cleaning ${next.bookTitle}",
                    detail = if (remaining > 1) "Book 1 of $remaining left · starting…" else "Starting…",
                    done = next.doneChunks,
                    total = next.totalChunks,
                )

                val res = BookCleaner.cleanBookResumable(
                    ctx = this,
                    bookId = next.bookId,
                    isCancelled = { cancelRequested },
                    onChunkProgress = { done, total, bookTitle ->
                        val pct = if (total > 0) (done * 100) / total else 0
                        notifyProgress(
                            title = "Cleaning $bookTitle",
                            detail = "Chunk $done / $total ($pct%)${if (remaining > 1) " · ${remaining - 1} more queued" else ""}",
                            done = done,
                            total = total,
                        )
                    },
                )

                if (cancelRequested) break

                res.onSuccess {
                    cleanedBooksCount++
                }.onFailure { err ->
                    BookCleaner.updateItem(this, next.bookId) {
                        it.copy(
                            status = BookCleaner.Status.ERROR,
                            statusNote = err.message ?: "Cleanup failed",
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                }
            }
        } finally {
            val wasCancelled = cancelRequested
            BookCleaner.updateRuntime(
                this,
                running = false,
                clearActive = true,
                statusMessage = when {
                    wasCancelled -> "Paused — progress saved"
                    cleanedBooksCount > 0 -> "Finished cleaning $cleanedBooksCount book${if (cleanedBooksCount == 1) "" else "s"}!"
                    else -> ""
                },
            )
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            if (!wasCancelled && cleanedBooksCount > 0) {
                postInfoNotification(
                    "Open Read cleanup complete",
                    "Cleaned $cleanedBooksCount book${if (cleanedBooksCount == 1) "" else "s"} — ready to read & listen!",
                )
            }
            stopSelf()
        }
    }

    private fun isCharging(): Boolean {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenReader::BookCleaner").apply {
                setReferenceCounted(false)
                acquire(8 * 60 * 60 * 1000L) // 8-hour overnight safety cap
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Open Read book cleanup", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows progress while Open Read cleans scanned books in the background or overnight"
                },
            )
        }
    }

    private fun openReaderPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        458,
        Intent(this, BookReaderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun buildProgressNotification(title: String, detail: String, done: Int, total: Int): Notification {
        val pausePi = PendingIntent.getService(
            this,
            459,
            Intent(this, BookCleanService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_menu_reader)
            .setContentTitle(title)
            .setContentText(detail)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total.coerceAtLeast(1), done.coerceAtMost(total.coerceAtLeast(1)), total <= 0)
            .setContentIntent(openReaderPendingIntent())
            .addAction(0, "Pause", pausePi)
            .build()
    }

    private fun notifyProgress(title: String, detail: String, done: Int, total: Int) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIF_ID, buildProgressNotification(title, detail, done, total)) }
    }

    private fun postInfoNotification(title: String, detail: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_menu_reader)
            .setContentTitle(title)
            .setContentText(detail)
            .setAutoCancel(true)
            .setContentIntent(openReaderPendingIntent())
            .build()
        runCatching { nm.notify(NOTIF_DONE_ID, n) }
    }

    override fun onDestroy() {
        cancelRequested = true
        workerJob?.cancel()
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "open_read_book_clean"
        private const val NOTIF_ID = 4581
        private const val NOTIF_DONE_ID = 4582
        const val ACTION_START = "helium314.keyboard.tts.CLEAN_START"
        const val ACTION_PAUSE = "helium314.keyboard.tts.CLEAN_PAUSE"
        const val EXTRA_FROM_SCHEDULE = "from_schedule"
    }
}

/** Schedules or launches the Open Read overnight cleanup queue. */
object BookCleanScheduler {
    private const val ALARM_REQ = 4580

    private fun alarmPendingIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx.applicationContext,
        ALARM_REQ,
        Intent(ctx.applicationContext, BookCleanAlarmReceiver::class.java).setAction(BookCleanAlarmReceiver.ACTION_TRIGGER),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun startNow(ctx: Context) {
        cancelSchedule(ctx)
        val app = ctx.applicationContext
        val i = Intent(app, BookCleanService::class.java).setAction(BookCleanService.ACTION_START)
        runCatching { app.startForegroundService(i) }
    }

    fun pauseNow(ctx: Context) {
        val app = ctx.applicationContext
        val i = Intent(app, BookCleanService::class.java).setAction(BookCleanService.ACTION_PAUSE)
        runCatching { app.startService(i) }
    }

    fun scheduleOvernight(ctx: Context, triggerAtMillis: Long) {
        val app = ctx.applicationContext
        BookCleaner.setSchedule(app, triggerAtMillis)
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val pi = alarmPendingIntent(app)
        val showPi = PendingIntent.getActivity(
            app,
            4583,
            Intent(app, BookReaderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // setAlarmClock wakes cleanly through Doze & grants background FGS exemption on Android 12-16!
        runCatching {
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMillis, showPi), pi)
        }.onFailure {
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi) }
        }
    }

    fun cancelSchedule(ctx: Context) {
        val app = ctx.applicationContext
        BookCleaner.clearSchedule(app)
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(alarmPendingIntent(app)) }
    }
}

/** Wakes [BookCleanService] at the user's scheduled overnight time (and restores timers after reboot). */
class BookCleanAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_TRIGGER -> {
                val app = ctx.applicationContext
                val i = Intent(app, BookCleanService::class.java)
                    .setAction(BookCleanService.ACTION_START)
                    .putExtra(BookCleanService.EXTRA_FROM_SCHEDULE, true)
                runCatching { app.startForegroundService(i) }
            }
            Intent.ACTION_BOOT_COMPLETED -> {
                val st = BookCleaner.load(ctx)
                if (st.scheduledAtMillis > System.currentTimeMillis() + 5_000L) {
                    BookCleanScheduler.scheduleOvernight(ctx, st.scheduledAtMillis)
                }
            }
        }
    }

    companion object {
        const val ACTION_TRIGGER = "helium314.keyboard.tts.CLEAN_ALARM_TRIGGER"
    }
}
