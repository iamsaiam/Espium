package com.aroet.espium.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.aroet.espium.MainActivity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Keeps process-owned transfers foregrounded until the last active task finishes. */
class DownloadForegroundService : Service() {
    private data class Progress(
        val title: String,
        val done: Long = 0L,
        val total: Long = -1L,
        val lastDone: Long = 0L,
        val lastTime: Long = System.currentTimeMillis(),
        val speedBps: Long = 0L,
    )
    private val activeTasks = linkedMapOf<String, Progress>()

    override fun onCreate() {
        super.onCreate()
        instance = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID)
        when (intent?.action) {
            ACTION_START -> {
                if (taskId != null && taskId in registeredTasks) {
                    activeTasks[taskId] = Progress(title = intent.getStringExtra(EXTRA_TITLE) ?: "Downloading file")
                }
                val notification = notification()
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    } else startForeground(NOTIFICATION_ID, notification)
                } catch (error: Exception) {
                    android.util.Log.e("DownloadService", "Could not start foreground notification", error)
                }
                if (activeTasks.isEmpty() && registeredTasks.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_PAUSE_TASK -> {
                if (taskId != null) {
                    DownloadRuntime.pause(taskId)
                }
            }
            ACTION_STOP_TASK -> {
                if (taskId != null) DownloadRuntime.requestGracefulStop(taskId)
            }
            else -> {
                if (activeTasks.isEmpty() && registeredTasks.isEmpty()) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun updateTask(taskId: String, title: String, done: Long, total: Long) {
        if (taskId !in registeredTasks || taskId !in activeTasks) return
        val prev = activeTasks[taskId] ?: Progress(title)
        val now = System.currentTimeMillis()
        val dt = (now - prev.lastTime).coerceAtLeast(100L)
        val bytesDiff = (done - prev.done).coerceAtLeast(0L)
        val currentSpeedBps = if (bytesDiff > 0) (bytesDiff * 1000L / dt) else prev.speedBps
        activeTasks[taskId] = Progress(
            title = title,
            done = done.coerceAtLeast(0L),
            total = total,
            lastDone = done,
            lastTime = now,
            speedBps = currentSpeedBps,
        )
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun finishTask(taskId: String) {
        if (taskId in registeredTasks) return
        activeTasks.remove(taskId)
        if (activeTasks.isEmpty() && registeredTasks.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else if (activeTasks.isNotEmpty()) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
        }
    }

    private fun notification(): Notification {
        val latest = activeTasks.values.lastOrNull() ?: Progress("Downloading file")
        val activeTaskId = activeTasks.keys.lastOrNull().orEmpty()
        val showProgress = getSharedPreferences("browser_download_settings", Context.MODE_PRIVATE)
            .getBoolean("show_progress_notifications", true)
        val percent = if (latest.total > 0L) {
            ((latest.done.toDouble() / latest.total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
        } else null
        val speedText = formatSpeed(latest.speedBps)
        val liveRecording = listOf(
            "Live recording",
            "Connecting to live stream",
            "Waiting for live segments",
            "Recording live",
            "Reconnecting live",
            "Finalizing live",
        ).any { latest.title.startsWith(it, ignoreCase = true) }

        val openDownloads = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_DOWNLOADS
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentIntent = PendingIntent.getActivity(
            this, NOTIFICATION_ID, openDownloads, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val textDetails = buildString {
            if (liveRecording) {
                append(formatBytes(latest.done)).append(" recorded")
                if (speedText.isNotBlank()) append(" · ").append(speedText)
                val state = latest.title.substringBefore(" ·")
                if (state.isNotBlank()) append(" · ").append(state)
            } else if (activeTasks.size > 1) {
                append(latest.title)
                if (speedText.isNotBlank()) append(" · ").append(speedText)
            } else {
                if (speedText.isNotBlank()) append(speedText)
                if (percent != null) {
                    if (isNotEmpty()) append(" · ")
                    append("$percent% complete")
                } else if (isEmpty()) {
                    append("Download in progress")
                }
            }
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (activeTasks.size > 1) "Downloading ${activeTasks.size} files" else latest.title)
            .setContentText(textDetails)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)

        if (activeTaskId.isNotBlank()) {
            val pauseIntent = Intent(this, DownloadForegroundService::class.java).apply {
                action = ACTION_PAUSE_TASK
                putExtra(EXTRA_TASK_ID, activeTaskId)
            }
            val pausePendingIntent = PendingIntent.getService(
                this, activeTaskId.hashCode(), pauseIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_media_pause, "Pause", pausePendingIntent)
            if (liveRecording && !latest.title.startsWith("Finalizing live", ignoreCase = true)) {
                val stopIntent = Intent(this, DownloadForegroundService::class.java).apply {
                    action = ACTION_STOP_TASK
                    putExtra(EXTRA_TASK_ID, activeTaskId)
                }
                val stopPendingIntent = PendingIntent.getService(
                    this,
                    activeTaskId.hashCode() xor 0x5A5A,
                    stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
            }
        }

        if (showProgress) builder.setProgress(100, percent ?: 0, percent == null)
        return builder.build()
    }

    private fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return ""
        val kb = bytesPerSec / 1024.0
        if (kb < 1024) return String.format(Locale.ROOT, "%.1f KB/s", kb)
        val mb = kb / 1024.0
        return String.format(Locale.ROOT, "%.1f MB/s", mb)
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024L * 1024L -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
        else -> String.format(Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        registeredTasks.toList().forEach { taskId ->
            registeredTasks.remove(taskId)
            DownloadRuntime.pause(taskId)
        }
        activeTasks.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        activeTasks.keys.toList().forEach { taskId ->
            registeredTasks.remove(taskId)
            DownloadRuntime.pause(taskId)
        }
        activeTasks.clear()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_OPEN_DOWNLOADS = "com.aroet.espium.download.OPEN_DOWNLOADS"
        private const val CHANNEL_ID = "espium_downloads"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_START = "com.aroet.espium.download.START"
        private const val ACTION_PAUSE_TASK = "com.aroet.espium.download.PAUSE_TASK"
        private const val ACTION_STOP_TASK = "com.aroet.espium.download.STOP_TASK"
        private const val EXTRA_TASK_ID = "task_id"
        private const val EXTRA_TITLE = "title"
        private val registeredTasks = ConcurrentHashMap.newKeySet<String>()
        private val mainHandler = Handler(Looper.getMainLooper())
        @Volatile private var instance: DownloadForegroundService? = null

        fun start(context: Context, taskId: String, title: String) {
            if (!registeredTasks.add(taskId)) return
            val appContext = context.applicationContext
            val intent = Intent(appContext, DownloadForegroundService::class.java)
                .setAction(ACTION_START).putExtra(EXTRA_TASK_ID, taskId).putExtra(EXTRA_TITLE, title)
            try {
                androidx.core.content.ContextCompat.startForegroundService(appContext, intent)
            } catch (error: Exception) {
                registeredTasks.remove(taskId)
                android.util.Log.e("DownloadService", "Foreground service start failed for task $taskId: ${error.message}", error)
            }
        }

        fun update(context: Context, taskId: String, title: String, done: Long, total: Long) {
            if (taskId !in registeredTasks) return
            mainHandler.post { instance?.updateTask(taskId, title, done, total) }
        }

        fun stop(context: Context, taskId: String, title: String? = null, fileUri: String? = null, mimeType: String? = null) {
            if (!registeredTasks.remove(taskId)) return
            mainHandler.post {
                instance?.finishTask(taskId)
                if (!fileUri.isNullOrBlank() && !mimeType.isNullOrBlank()) {
                    notifyComplete(context, taskId, title ?: "Downloaded Media", fileUri, mimeType)
                }
            }
        }

        private fun notifyComplete(context: Context, taskId: String, title: String, fileUri: String, mimeType: String) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val openIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(android.net.Uri.parse(fileUri), mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val playPendingIntent = PendingIntent.getActivity(
                context, taskId.hashCode(), openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, android.net.Uri.parse(fileUri))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val sharePendingIntent = PendingIntent.getActivity(
                context, taskId.hashCode() + 1, Intent.createChooser(shareIntent, "Share Downloaded File"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Download Complete")
                .setContentText(title)
                .setContentIntent(playPendingIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .addAction(android.R.drawable.ic_media_play, "Open", playPendingIntent)
                .addAction(android.R.drawable.ic_menu_share, "Share", sharePendingIntent)
                .build()
            try {
                manager.notify(taskId.hashCode(), notification)
            } catch (e: Exception) {
                android.util.Log.e("DownloadService", "Could not send completion notification: ${e.message}")
            }
        }
    }
}
