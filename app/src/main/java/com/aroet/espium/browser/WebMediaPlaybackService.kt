package com.aroet.espium.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.aroet.espium.R

/** Exposes Gecko website playback to Android's lock screen and media controls. */
class WebMediaPlaybackService : Service() {
    private lateinit var systemSession: MediaSession
    private var title = "Espium"
    private var artist = "Web audio"
    private var playing = false

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Website media", NotificationManager.IMPORTANCE_LOW),
        )
        systemSession = MediaSession(this, "Espium website media").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    WebMediaPlaybackBridge.currentSession?.play()
                    playing = true
                    refreshNotification()
                }

                override fun onPause() {
                    WebMediaPlaybackBridge.currentSession?.pause()
                    playing = false
                    refreshNotification()
                }

                override fun onStop() {
                    WebMediaPlaybackBridge.currentSession?.stop()
                    playing = false
                    refreshNotification()
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val activeSession = WebMediaPlaybackBridge.currentSession
                WebMediaPlaybackBridge.currentSession = null
                activeSession?.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_PLAY -> {
                WebMediaPlaybackBridge.currentSession?.play()
                playing = true
            }
            ACTION_PAUSE -> {
                WebMediaPlaybackBridge.currentSession?.pause()
                playing = false
            }
        }
        title = intent?.getStringExtra(EXTRA_TITLE)?.takeIf(String::isNotBlank) ?: title
        artist = intent?.getStringExtra(EXTRA_ARTIST)?.takeIf(String::isNotBlank) ?: artist
        if (intent?.hasExtra(EXTRA_PLAYING) == true) playing = intent.getBooleanExtra(EXTRA_PLAYING, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification())
        }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun refreshNotification() {
        val state = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build()
        systemSession.setPlaybackState(state)
        systemSession.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .build(),
        )
        val updatedNotification = notification()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            try {
                NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, updatedNotification)
            } catch (_: SecurityException) {
            }
        }
    }

    private fun notification(): Notification {
        val toggleAction = if (playing) ACTION_PAUSE else ACTION_PLAY
        val toggleLabel = if (playing) "Pause" else "Play"
        val toggleIcon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val toggle = PendingIntent.getService(
            this,
            1,
            Intent(this, WebMediaPlaybackService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, WebMediaPlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        refreshSystemSessionOnly()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_espium)
            .setContentTitle(title)
            .setContentText(artist)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, toggleIcon), toggleLabel, toggle).build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Stop", stop).build())
            .setStyle(Notification.MediaStyle().setMediaSession(systemSession.sessionToken).setShowActionsInCompactView(0, 1))
            .build()
    }

    private fun refreshSystemSessionOnly() {
        val state = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build()
        systemSession.setPlaybackState(state)
        systemSession.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .build(),
        )
    }

    override fun onDestroy() {
        systemSession.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "espium_website_media"
        private const val NOTIFICATION_ID = 4103
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ARTIST = "artist"
        private const val EXTRA_PLAYING = "playing"
        private const val ACTION_START = "com.aroet.espium.media.START"
        private const val ACTION_UPDATE = "com.aroet.espium.media.UPDATE"
        private const val ACTION_PLAY = "com.aroet.espium.media.PLAY"
        private const val ACTION_PAUSE = "com.aroet.espium.media.PAUSE"
        private const val ACTION_STOP = "com.aroet.espium.media.STOP"

        fun start(context: Context, title: String, artist: String, playing: Boolean = false) = send(context, ACTION_START, title, artist, playing)
        fun update(context: Context, title: String, artist: String, playing: Boolean) = send(context, ACTION_UPDATE, title, artist, playing)
        fun stop(context: Context) {
            context.stopService(Intent(context, WebMediaPlaybackService::class.java))
        }

        private fun send(context: Context, action: String, title: String, artist: String, playing: Boolean) {
            val intent = Intent(context, WebMediaPlaybackService::class.java).setAction(action)
                .putExtra(EXTRA_TITLE, title).putExtra(EXTRA_ARTIST, artist).putExtra(EXTRA_PLAYING, playing)
            ContextCompat.startForegroundService(context, intent)
        }
    }
}

object WebMediaPlaybackBridge {
    @Volatile var currentSession: org.mozilla.geckoview.MediaSession? = null
}
