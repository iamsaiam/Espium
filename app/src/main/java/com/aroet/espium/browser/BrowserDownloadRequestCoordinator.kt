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

/** Gecko-initiated download handoff and pending direct-download actions. */
internal fun BrowserViewModel.coordinateReceiveDownload(session: GeckoSession, response: WebResponse, detectedFormat: String? = null) {
    if (response.statusCode !in 200..299) {
        response.body?.let { runCatching { it.close() } }
        _downloadMessage.value = "Couldn't download this file (HTTP ${response.statusCode})."
        return
    }
    val body = response.body
    if (body == null) {
        _downloadMessage.value = "This download has no readable file data."
        return
    }
    _pendingDownload.value?.response?.body?.let { oldBody -> runCatching { oldBody.close() } }
    val responseMimeType = response.headers.entries
        .firstOrNull { it.key.equals("content-type", ignoreCase = true) }
        ?.value?.substringBefore(';')?.trim()?.takeIf { it.isNotBlank() }
        ?: "application/octet-stream"
    val mimeType = responseMimeType
    val disposition = response.headers.entries
        .firstOrNull { it.key.equals("content-disposition", ignoreCase = true) }
        ?.value.orEmpty()
    val fileName = DownloadFileManager.downloadFileName(disposition, response.uri, mimeType, detectedFormat) { url, mime -> BrowserViewModel.mediaFormat(url, mime) }
    _pendingDownload.value = PendingBrowserDownload(
        id = UUID.randomUUID().toString(),
        fileName = fileName,
        mimeType = mimeType,
        sourceUrl = response.uri,
        response = response,
        privateMode = _tabs.value.firstOrNull { it.session === session }?.privateMode == true,
        requestReferer = _tabs.value.firstOrNull { it.session === session }?.url.orEmpty(),
    )
}

internal fun BrowserViewModel.coordinateCancelPendingDownload() {
    _pendingDownload.value?.response?.body?.let { body -> runCatching { body.close() } }
    _pendingDownload.value = null
}

internal fun BrowserViewModel.coordinateSavePendingDownload(destination: Uri? = null) {
    val pending = _pendingDownload.value ?: return
    _pendingDownload.value = null
    val appContext = getApplication<Application>()
    val job = DownloadRuntime.scope.launch(start = CoroutineStart.LAZY) {
        DownloadRuntime.recoverOnce { repository.recoverInterruptedDownloads() }
        val resolver = appContext.contentResolver
        var outputUri: Uri? = destination
        var isPendingMediaStore = false
        var taskCreated = false
        try {
            if (outputUri == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, pending.fileName)
                    put(MediaStore.Downloads.MIME_TYPE, pending.mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Espium/${DownloadFileManager.espiumDownloadFolder(pending.mimeType, pending.fileName)}")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                outputUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Could not create a file in Downloads/Espium.")
                isPendingMediaStore = true
            } else if (outputUri == null) {
                val directory = getApplication<Application>().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IllegalStateException("Device storage is unavailable.")
                val targetDirectory = File(directory, "Espium/${DownloadFileManager.espiumDownloadFolder(pending.mimeType, pending.fileName)}").apply { mkdirs() }
                val file = File(targetDirectory, pending.fileName)
                outputUri = Uri.fromFile(file)
            }

            val target = outputUri ?: throw IllegalStateException("No save location was selected.")
            val body = pending.response.body ?: throw IllegalStateException("Download data is no longer available.")
            val totalBytes = pending.response.headers.entries
                .firstOrNull { it.key.equals("content-length", ignoreCase = true) }
                ?.value?.toLongOrNull() ?: -1L
            val tempFile = File(appContext.filesDir, "downloads/${pending.id}.part").apply {
                parentFile?.mkdirs()
            }
            val entry = DownloadEntry(
                id = pending.id,
                fileName = pending.fileName,
                mimeType = pending.mimeType,
                uri = target.toString(),
                storageLocation = if (destination != null) DownloadFileManager.downloadLocationLabel(destination) else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Downloads/Espium/${DownloadFileManager.espiumDownloadFolder(pending.mimeType, pending.fileName)}" else "App storage/Download/Espium/${DownloadFileManager.espiumDownloadFolder(pending.mimeType, pending.fileName)}",
                sourceUrl = pending.sourceUrl,
                sizeBytes = 0L,
                downloadedAt = System.currentTimeMillis(),
                status = DownloadStatus.QUEUED,
                totalBytes = totalBytes,
                temporaryPath = tempFile.absolutePath,
                supportsResume = pending.response.headers.entries.any { it.key.equals("accept-ranges", true) && it.value.contains("bytes", true) },
                etag = pending.response.headers.entries.firstOrNull { it.key.equals("etag", true) }?.value.orEmpty(),
                lastModified = pending.response.headers.entries.firstOrNull { it.key.equals("last-modified", true) }?.value.orEmpty(),
                privateMode = pending.privateMode,
                requestReferer = pending.requestReferer,
            )
            repository.upsertDownloadTask(entry)
            taskCreated = true
            DownloadForegroundService.start(appContext, pending.id, pending.fileName)
            transferDownload(entry, body, isPendingMediaStore)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (!taskCreated && destination == null) outputUri?.let { uri -> runCatching { resolver.delete(uri, null, null) } }
            _downloadMessage.value = "Download failed: ${error.message ?: "could not save file"}"
        } finally {
            pending.response.body?.let { body -> runCatching { body.close() } }
            DownloadForegroundService.stop(appContext, pending.id)
            currentCoroutineContext()[Job]?.let { downloadJobs.remove(pending.id, it) }
        }
    }
    downloadJobs[pending.id] = job
    job.start()
}
