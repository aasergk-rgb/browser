package com.kumo.browser

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Foreground service that keeps the process alive while a web page plays audio/video in the
 * background and exposes a system media session (notification, lock screen, headset buttons).
 */
class MediaPlaybackService : Service() {

    companion object {
        private const val CHANNEL = "media_playback"
        private const val NOTIF_ID = 42
        const val ACTION_UPDATE = "com.kumo.browser.UPDATE"
        const val ACTION_CMD = "com.kumo.browser.CMD"
        const val EXTRA_CMD = "cmd"

        @Volatile private var running = false

        fun update(c: Context) {
            if (!MediaHub.serviceEnabled) return
            val s = MediaHub.state
            val hasSession = MediaHub.activeWebView != null && (s.playing || s.position > 0 || s.duration > 0)
            if (!hasSession) {
                if (running) c.stopService(Intent(c, MediaPlaybackService::class.java))
                return
            }
            if (!s.playing && !running) return // don't start a service just for a paused element
            val i = Intent(c, MediaPlaybackService::class.java).setAction(ACTION_UPDATE)
            try {
                ContextCompat.startForegroundService(c, i)
            } catch (e: Exception) {
                // Starting from background may be disallowed (Android 12+); ignore
            }
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, MediaPlaybackService::class.java))
        }
    }

    private lateinit var session: MediaSessionCompat
    private var wakeLock: PowerManager.WakeLock? = null
    private val io = Executors.newSingleThreadExecutor()
    private var artUrl: String? = null
    private var artBitmap: Bitmap? = null
    private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel_media), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
            )
        }
        session = MediaSessionCompat(this, "KumoBrowser").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = MediaHub.command("play")
                override fun onPause() = MediaHub.command("pause")
                override fun onSkipToNext() = MediaHub.command("next")
                override fun onSkipToPrevious() = MediaHub.command("prev")
                override fun onFastForward() = MediaHub.command("seek", MediaHub.state.position + 10)
                override fun onRewind() = MediaHub.command("seek", (MediaHub.state.position - 10).coerceAtLeast(0.0))
                override fun onSeekTo(pos: Long) = MediaHub.command("seek", pos / 1000.0)
                override fun onStop() {
                    MediaHub.command("pause")
                    stopSelf()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CMD -> {
                when (val cmd = intent.getStringExtra(EXTRA_CMD)) {
                    "close" -> {
                        MediaHub.command("pause")
                        showNotification() // must call startForeground at least once
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    null -> {}
                    else -> MediaHub.command(cmd)
                }
            }
        }
        showNotification()
        return START_NOT_STICKY
    }

    @SuppressLint("WakelockTimeout")
    private fun showNotification() {
        val s = MediaHub.state
        val title = s.title.ifBlank { getString(R.string.app_name) }
        val artist = s.artist.ifBlank { MediaHub.ownerLabel.ifBlank { hostOf(s.page) } }

        if (s.artwork.isNotBlank() && s.artwork != artUrl) {
            artUrl = s.artwork
            artBitmap = null
            val url = s.artwork
            io.execute {
                val bmp = loadBitmap(url)
                if (bmp != null && url == artUrl) {
                    artBitmap = bmp
                    android.os.Handler(mainLooper).post { if (running) showNotification() }
                }
            }
        } else if (s.artwork.isBlank()) {
            artUrl = null; artBitmap = null
        }

        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, s.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, (s.duration * 1000).toLong())
        artBitmap?.let { metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it) }
        session.setMetadata(metadata.build())

        val actions = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_FAST_FORWARD or PlaybackStateCompat.ACTION_REWIND or
                (if (s.duration > 0) PlaybackStateCompat.ACTION_SEEK_TO else 0L)
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(
                    if (s.playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                    (s.position * 1000).toLong(),
                    if (s.playing) s.rate.toFloat() else 0f
                )
                .build()
        )

        val contentIntent = PendingIntent.getActivity(
            this, 0,
            MediaHub.ownerIntentFactory?.invoke() ?: Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(artist)
            .setLargeIcon(artBitmap)
            .setContentIntent(contentIntent)
            .setDeleteIntent(cmdIntent("close", 9))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(s.playing)
            .addAction(R.drawable.ic_skip_prev, getString(R.string.prev), cmdIntent("prev", 1))
            .addAction(
                if (s.playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (s.playing) R.string.pause else R.string.play),
                cmdIntent(if (s.playing) "pause" else "play", 2)
            )
            .addAction(R.drawable.ic_skip_next, getString(R.string.next), cmdIntent("next", 3))
            .addAction(R.drawable.ic_close, getString(R.string.close), cmdIntent("close", 4))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        val n = b.build()
        if (!inForeground) {
            try {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, n,
                    if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
                )
                inForeground = true
            } catch (e: Exception) {
                stopSelf()
                return
            }
        } else {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
        }

        // Keep the CPU awake while audio is playing with the screen off
        if (s.playing) {
            if (wakeLock == null) {
                wakeLock = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KumoBrowser:media").apply {
                        setReferenceCounted(false)
                    }
            }
            wakeLock?.acquire(3 * 60 * 60 * 1000L)
        } else {
            wakeLock?.release()
        }
    }

    private fun cmdIntent(cmd: String, req: Int): PendingIntent =
        PendingIntent.getService(
            this, req,
            Intent(this, MediaPlaybackService::class.java).setAction(ACTION_CMD).putExtra(EXTRA_CMD, cmd),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun hostOf(url: String) = try { android.net.Uri.parse(url).host ?: "" } catch (e: Exception) { "" }

    private fun loadBitmap(url: String): Bitmap? = try {
        if (url.startsWith("data:")) {
            val b64 = url.substringAfter("base64,", "")
            val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            android.webkit.CookieManager.getInstance().getCookie(url)?.let { conn.setRequestProperty("Cookie", it) }
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        }
    } catch (e: Exception) { null }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep playing if another task (e.g. a web app) still exists; otherwise the activity's
        // onDestroy will release the hub and stop us.
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        running = false
        inForeground = false
        wakeLock?.release()
        session.isActive = false
        session.release()
        io.shutdownNow()
        super.onDestroy()
    }
}
