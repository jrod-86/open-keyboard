// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import helium314.keyboard.latin.R
import java.io.File

/**
 * Foreground MediaSession playback service for Open Reader (tests 410 & 421, Jarrod).
 * - Shows a native Android / Samsung One UI lock-screen & shade media player card (title, voice, cover art, Prev / Play-Pause / Next).
 * - Routes Bluetooth / truck stereo / earbud Play-Pause & Prev/Next buttons straight to Open Reader.
 * - Holds a partial wake lock while actively reading so books continue smoothly with the screen off.
 */
class ReaderPlaybackService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaSession: MediaSession? = null
    private var lastTitle: String = "Open Reader"
    private var lastSubtitle: String = "Reading aloud"
    private var lastThumb: String = ""
    private var lastPlaying: Boolean = true

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        mediaSession = MediaSession(this, "OpenReader").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { onTogglePlayRequested?.invoke(true) }
                override fun onPause() { onTogglePlayRequested?.invoke(false) }
                override fun onStop() { onStopRequested?.invoke() }
                override fun onSkipToPrevious() { onPrevRequested?.invoke() }
                override fun onSkipToNext() { onNextRequested?.invoke() }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                onStopRequested?.invoke()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PREV -> {
                onPrevRequested?.invoke()
                return START_NOT_STICKY
            }
            ACTION_NEXT -> {
                onNextRequested?.invoke()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> {
                onTogglePlayRequested?.invoke(!lastPlaying)
                return START_NOT_STICKY
            }
        }

        lastTitle = intent?.getStringExtra(EXTRA_TITLE)?.ifBlank { "Open Reader" } ?: lastTitle
        lastSubtitle = intent?.getStringExtra(EXTRA_SUBTITLE)?.ifBlank { "Open Reader" } ?: lastSubtitle
        lastThumb = intent?.getStringExtra(EXTRA_THUMB).orEmpty()
        lastPlaying = intent?.getBooleanExtra(EXTRA_PLAYING, true) ?: true

        updateMediaSession()
        val notif = buildMediaNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        if (lastPlaying) acquireWakeLock() else releaseWakeLock()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releaseWakeLock()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
        super.onDestroy()
    }

    private fun updateMediaSession() {
        val session = mediaSession ?: return
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SKIP_TO_NEXT
        val state = PlaybackState.Builder()
            .setActions(actions)
            .setState(
                if (lastPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                if (lastPlaying) 1.0f else 0f,
            )
            .build()
        session.setPlaybackState(state)

        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, lastTitle)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, lastSubtitle)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, "Open Reader")
        if (lastThumb.isNotBlank()) {
            val f = File(lastThumb)
            if (f.isFile) {
                runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()?.let { bmp ->
                    meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bmp)
                }
            }
        }
        session.setMetadata(meta.build())
        session.isActive = true
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenReader::BackgroundPlayback").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        wakeLock = null
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Open Reader playback",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Lock-screen controls and background playback for Open Reader"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun buildMediaNotification(): Notification {
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openIntent = Intent(this, BookReaderActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(this, 1, openIntent, piFlags)

        fun svcPi(action: String, req: Int): PendingIntent =
            PendingIntent.getService(this, req, Intent(this, ReaderPlaybackService::class.java).setAction(action), piFlags)

        val prevAction = Notification.Action.Builder(
            android.R.drawable.ic_media_previous, "Previous", svcPi(ACTION_PREV, 2)
        ).build()
        val playPauseAction = Notification.Action.Builder(
            if (lastPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            if (lastPlaying) "Pause" else "Play",
            svcPi(ACTION_TOGGLE, 3),
        ).build()
        val nextAction = Notification.Action.Builder(
            android.R.drawable.ic_media_next, "Next", svcPi(ACTION_NEXT, 4)
        ).build()

        val style = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        mediaSession?.sessionToken?.let { style.setMediaSession(it) }

        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        b.setSmallIcon(R.drawable.ic_menu_reader)
            .setContentTitle(lastTitle)
            .setContentText(lastSubtitle)
            .setOngoing(lastPlaying)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openPi)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .setStyle(style)

        if (lastThumb.isNotBlank()) {
            val f = File(lastThumb)
            if (f.isFile) {
                runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()?.let { b.setLargeIcon(it) }
            }
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL_ID = "open_reader_playback"
        private const val NOTIF_ID = 4109
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_THUMB = "thumb"
        private const val EXTRA_PLAYING = "playing"
        private const val ACTION_PREV = "helium314.keyboard.tts.READER_PREV"
        private const val ACTION_TOGGLE = "helium314.keyboard.tts.READER_TOGGLE"
        private const val ACTION_NEXT = "helium314.keyboard.tts.READER_NEXT"
        private const val ACTION_STOP = "helium314.keyboard.tts.READER_STOP"

        @Volatile var onStopRequested: (() -> Unit)? = null
        @Volatile var onTogglePlayRequested: ((Boolean) -> Unit)? = null
        @Volatile var onPrevRequested: (() -> Unit)? = null
        @Volatile var onNextRequested: (() -> Unit)? = null

        fun start(
            ctx: Context,
            bookTitle: String,
            subtitle: String = "Open Reader",
            playing: Boolean = true,
            thumbPath: String = "",
        ) {
            runCatching {
                val i = Intent(ctx, ReaderPlaybackService::class.java)
                    .putExtra(EXTRA_TITLE, bookTitle)
                    .putExtra(EXTRA_SUBTITLE, subtitle)
                    .putExtra(EXTRA_PLAYING, playing)
                    .putExtra(EXTRA_THUMB, thumbPath)
                ContextCompat.startForegroundService(ctx, i)
            }
        }

        fun stop(ctx: Context) {
            runCatching {
                ctx.stopService(Intent(ctx, ReaderPlaybackService::class.java))
            }
        }
    }
}
