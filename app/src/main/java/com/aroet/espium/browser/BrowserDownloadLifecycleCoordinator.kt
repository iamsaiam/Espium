@file:Suppress("DEPRECATION", "OPT_IN_USAGE", "OPT_IN_USAGE_ERROR", "OPT_IN_IS_NOT_ENABLED")

package com.aroet.espium.browser

import android.app.Application
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aroet.espium.EspiumApplication
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.data.BrowserPrivacySettings
import com.aroet.espium.data.BrowserRepository
import com.aroet.espium.data.AddressProfile
import com.aroet.espium.data.AutofillRepository
import com.aroet.espium.data.PaymentCard
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.TorrentDownloadEntry
import com.aroet.espium.data.DeniedAndroidPermission
import com.aroet.espium.data.HistoryEntry
import com.aroet.espium.engine.SecurePermissionDelegate
import com.aroet.espium.download.DownloadFileManager
import com.aroet.espium.download.deleteSegments
import com.aroet.espium.download.transferDirectDownload
import com.aroet.espium.download.cleanupHlsParts
import com.aroet.espium.download.hlsSegmentFile
import com.aroet.espium.download.transferHlsDownloadEngine
import com.aroet.espium.download.cleanupDashParts
import com.aroet.espium.download.dashSegmentFile
import com.aroet.espium.download.transferDashDownloadEngine
import com.aroet.espium.download.transferLiveDashRecordingEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ContentBlockingController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.TranslationsController
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.Locale
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import android.util.SparseArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Pause/resume controls, connectivity recovery, and temporary-file cleanup. */
internal fun BrowserViewModel.coordinatePauseDownload(id: String) {
    DownloadRuntime.pause(id)
}

internal fun BrowserViewModel.coordinateStopLiveRecording(id: String) {
    DownloadRuntime.requestGracefulStop(id)
    if (downloadJobs[id]?.isActive != true) {
        viewModelScope.launch(Dispatchers.IO) {
            val task = repository.getDownloadTask(id) ?: return@launch
            val isLive = task.mimeType in setOf(BrowserViewModel.HLS_DOWNLOAD_MIME, BrowserViewModel.DASH_DOWNLOAD_MIME) &&
                runCatching { org.json.JSONObject(task.sourceUrl).optString("mode") == "live" }.getOrDefault(false)
            if (isLive && task.status !in setOf(DownloadStatus.COMPLETED, DownloadStatus.CANCELLED)) resumeDownload(id)
        }
    }
    _downloadMessage.value = "Stopping live recording after the current segment…"
}

/** Recreates Espium's pending MediaStore row before a retried adaptive transfer. Older app
 * versions deleted this row on failure while leaving its URI in the task database. */
private suspend fun BrowserViewModel.resetAdaptiveMediaStoreDestination(task: DownloadEntry): DownloadEntry {
    val context = getApplication<Application>()
    val resolver = context.contentResolver
    val sourcePlan = runCatching { org.json.JSONObject(task.sourceUrl) }.getOrNull()
    val audioOnly = sourcePlan?.optBoolean("audioOnly", false) == true
    val outputMime = when {
        audioOnly -> "audio/mp4"
        task.fileName.endsWith(".ts", true) -> "video/mp2t"
        else -> "video/mp4"
    }
    val subfolder = task.storageLocation.removePrefix("Downloads/Espium").trimStart('/')
        .ifBlank { DownloadFileManager.espiumDownloadFolder(outputMime, task.fileName) }
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, task.fileName)
        put(MediaStore.Downloads.MIME_TYPE, outputMime)
        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Espium/$subfolder")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val replacement = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: throw IllegalStateException("Couldn't prepare a new Espium download destination")
    val oldUri = Uri.parse(task.uri)
    val updated = task.copy(uri = replacement.toString())
    repository.upsertDownloadTask(updated)
    runCatching { resolver.delete(oldUri, null, null) }
    return updated
}

internal fun BrowserViewModel.coordinateResumeDownload(id: String) {
    val previousJob = downloadJobs[id]
    if (previousJob?.isActive == true) return
    val job = DownloadRuntime.scope.launch(start = CoroutineStart.LAZY) {
        try {
            previousJob?.join()
            DownloadRuntime.recoverOnce { repository.recoverInterruptedDownloads() }
            var task = repository.getDownloadTask(id) ?: return@launch
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                task.mimeType in setOf(BrowserViewModel.HLS_DOWNLOAD_MIME, BrowserViewModel.DASH_DOWNLOAD_MIME) &&
                DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation)
            ) {
                task = resetAdaptiveMediaStoreDestination(task)
            }
            val isLiveRecording = task.mimeType in setOf(BrowserViewModel.HLS_DOWNLOAD_MIME, BrowserViewModel.DASH_DOWNLOAD_MIME) &&
                runCatching { org.json.JSONObject(task.sourceUrl).optString("mode") == "live" }.getOrDefault(false)
            DownloadForegroundService.start(
                getApplication(), task.id,
                if (isLiveRecording) "Recording live · ${task.fileName}" else task.fileName,
            )
            if (task.mimeType == BrowserViewModel.HLS_DOWNLOAD_MIME) {
                transferHlsDownload(task, mediaStorePending = DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation))
            } else if (task.mimeType == BrowserViewModel.DASH_DOWNLOAD_MIME) {
                transferDashDownload(task, mediaStorePending = DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation))
            } else transferDownload(task, fallbackStream = null, mediaStorePending = DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation))
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            repository.getDownloadTask(id)?.takeIf { it.status == DownloadStatus.QUEUED }?.let {
                repository.upsertDownloadTask(it.copy(status = DownloadStatus.FAILED, errorMessage = error.message.orEmpty()))
            }
            _downloadMessage.value = "Download failed: ${error.message ?: "could not resume"}"
        } finally {
            DownloadForegroundService.stop(getApplication(), id)
            currentCoroutineContext()[Job]?.let { downloadJobs.remove(id, it) }
        }
    }
    downloadJobs[id] = job
    job.start()
}

internal fun BrowserViewModel.coordinateRefreshDownloadUrl(
    id: String,
    newSourceUrl: String,
    newReferer: String = "",
    newHeadersJson: String = "",
) {
    viewModelScope.launch(Dispatchers.IO) {
        val task = repository.getDownloadTask(id) ?: return@launch
        val updatedReferer = newReferer.ifBlank { task.requestReferer }
        val updatedHeaders = newHeadersJson.ifBlank { task.requestHeadersJson }
        val updatedTask = task.copy(
            sourceUrl = newSourceUrl,
            requestReferer = updatedReferer,
            requestHeadersJson = updatedHeaders,
            errorMessage = "",
            status = if (task.status == DownloadStatus.FAILED) DownloadStatus.PAUSED else task.status,
        )
        repository.upsertDownloadTask(updatedTask)
        _downloadMessage.value = "Download link refreshed successfully"
        if (updatedTask.status == DownloadStatus.PAUSED) {
            resumeDownload(id)
        }
    }
}

internal suspend fun BrowserViewModel.coordinatePersistCancelledDownload(entry: DownloadEntry) {
    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        repository.upsertDownloadTask(entry)
    }
}

internal fun BrowserViewModel.coordinateSetupNetworkMonitoring() {
    val connectivityManager = getApplication<Application>().getSystemService(Application.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
    val networkRequest = android.net.NetworkRequest.Builder()
        .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()

    networkCallback = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
            val isWifi = capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                    capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            val wifiOnlySetting = browserDownloadPreferences.getBoolean("download_wifi_only", false)
            if (wifiOnlySetting && !isWifi) {
                pauseActiveDownloadsForWifi()
            } else if (wifiOnlySetting && isWifi) {
                resumeAutoPausedDownloadsForWifi()
            }
        }
        override fun onLost(network: android.net.Network) {
            val wifiOnlySetting = browserDownloadPreferences.getBoolean("download_wifi_only", false)
            if (wifiOnlySetting) {
                pauseActiveDownloadsForWifi()
            }
        }
    }
    runCatching { connectivityManager.registerNetworkCallback(networkRequest, networkCallback!!) }
}

internal fun BrowserViewModel.coordinatePauseActiveDownloadsForWifi() {
    val active = _downloads.value.filter {
        it.status in setOf(
            DownloadStatus.DOWNLOADING,
            DownloadStatus.QUEUED,
            DownloadStatus.CONNECTING,
            DownloadStatus.WAITING_FOR_SEGMENTS,
            DownloadStatus.RECORDING,
            DownloadStatus.RECONNECTING,
            DownloadStatus.FINALIZING,
        )
    }
    if (active.isNotEmpty()) {
        active.forEach { task ->
            wifiAutoPausedTaskIds.add(task.id)
            pauseDownload(task.id)
        }
        _downloadMessage.value = "Downloads paused: Waiting for Wi-Fi network"
    }
}

internal fun BrowserViewModel.coordinateResumeAutoPausedDownloadsForWifi() {
    if (wifiAutoPausedTaskIds.isNotEmpty()) {
        val toResume = wifiAutoPausedTaskIds.toList()
        wifiAutoPausedTaskIds.clear()
        toResume.forEach { taskId ->
            resumeDownload(taskId)
        }
        _downloadMessage.value = "Wi-Fi connected: Resuming downloads"
    }
}

internal fun BrowserViewModel.coordinateCleanOrphanedCacheAndTempFiles() {
    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val context = getApplication<Application>()
            val downloadsDir = File(context.filesDir, "downloads")
            if (downloadsDir.exists() && downloadsDir.isDirectory) {
                val activeTempPaths = (repository.getAllDownloadTasks() + activeDownloadEntries + completedDownloadEntries)
                    .map { it.temporaryPath }
                    .toSet()

                downloadsDir.listFiles()?.forEach { file ->
                    val path = file.absolutePath
                    val baseTempPath = path.substringBefore(".part").substringBefore(".seg").substringBefore(".video").substringBefore(".audio")
                    val isUsed = activeTempPaths.any { tempPath ->
                        path == tempPath || baseTempPath == tempPath || path.startsWith("$tempPath.")
                    }
                    if (!isUsed && (System.currentTimeMillis() - file.lastModified() > 24L * 60L * 60L * 1000L)) {
                        file.deleteRecursively()
                    }
                }
            }

            val cacheDir = context.cacheDir
            if (cacheDir.exists() && cacheDir.isDirectory) {
                cacheDir.listFiles()?.forEach { file ->
                    if (file.name != "geckoview" && (System.currentTimeMillis() - file.lastModified() > 7L * 24L * 60L * 60L * 1000L)) {
                        file.deleteRecursively()
                    }
                }
            }
        }
    }
}
