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

/** Download history, removal approval, and safe file deletion operations. */
internal fun BrowserViewModel.coordinateRemoveDownloadFromHistory(id: String) {
    if (id.startsWith("torrent:")) {
        TorrentDownloadService.remove(getApplication(), id.removePrefix("torrent:"))
        return
    }
    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        downloadCalls.remove(id)?.forEach { it.cancel() }
        downloadBodies.remove(id)?.forEach { runCatching { it.close() } }
        downloadJobs[id]?.cancelAndJoin()
        val active = repository.getDownloadTask(id)
        if (active != null) {
            runCatching {
                if (active.mimeType == BrowserViewModel.HLS_DOWNLOAD_MIME) cleanupHlsParts(active)
                else if (active.mimeType == BrowserViewModel.DASH_DOWNLOAD_MIME) cleanupDashParts(active)
                else {
                    File(active.temporaryPath).delete()
                    deleteSegments(active)
                }
            }
            active.uri.takeIf { it.isNotBlank() }?.let { uri ->
                runCatching { getApplication<Application>().contentResolver.delete(Uri.parse(uri), null, null) }
            }
            repository.removeDownloadTask(id)
        }
        repository.removeDownloadFromHistory(id)
    }
}

internal fun BrowserViewModel.coordinateToggleDownload(id: String) {
    if (id.startsWith("torrent:")) {
        TorrentDownloadService.toggle(getApplication(), id.removePrefix("torrent:"))
        return
    }
    val item = _downloads.value.firstOrNull { it.id == id } ?: return
    if (item.status in setOf(
            DownloadStatus.DOWNLOADING,
            DownloadStatus.QUEUED,
            DownloadStatus.CONNECTING,
            DownloadStatus.WAITING_FOR_SEGMENTS,
            DownloadStatus.RECORDING,
            DownloadStatus.RECONNECTING,
            DownloadStatus.FINALIZING,
            DownloadStatus.CONVERTING_AUDIO,
        )) pauseDownload(id)
    else if (item.status == DownloadStatus.PAUSED || item.status == DownloadStatus.FAILED) resumeDownload(id)
}

internal fun BrowserViewModel.coordinateDeleteDownloadsFromDevice(entries: List<DownloadEntry>) {
    if (entries.isEmpty()) return
    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val context = getApplication<Application>()
        if (_downloadDeleteApproval.value != null || pendingMediaStoreDelete != null) {
            _downloadMessage.value = "Finish the current Android delete confirmation first."
            return@launch
        }
        deleteEntriesDirectly(context, entries)
    }
}

internal fun BrowserViewModel.coordinateConsumeDownloadDeleteApproval(requestId: Long) {
    if (_downloadDeleteApproval.value?.requestId == requestId) {
        _downloadDeleteApproval.value = null
    }
}

internal fun BrowserViewModel.coordinateCompleteDownloadDeleteApproval(approved: Boolean) {
    val pending = pendingMediaStoreDelete ?: return
    pendingMediaStoreDelete = null
    _downloadDeleteApproval.value = null
    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        val deletedCount = pending.alreadyDeletedCount + if (approved) pending.entries.size else 0
        val failed = pending.failedFileNames + if (approved) emptyList() else pending.entries.map { it.fileName }
        if (approved) pending.entries.forEach { repository.removeDownloadFromHistory(it.id) }
        _downloadMessage.value = when {
            failed.isEmpty() -> "Deleted $deletedCount ${if (deletedCount == 1) "file" else "files"} from this device."
            deletedCount == 0 -> "Couldn't delete ${failed.take(2).joinToString()}. They remain in download history."
            else -> "Deleted $deletedCount files. Couldn't delete ${failed.take(2).joinToString()}."
        }
    }
}

internal suspend fun BrowserViewModel.coordinateDeleteEntriesDirectly(context: Context, entries: List<DownloadEntry>) {
    if (entries.isEmpty()) return
    var deletedCount = 0
    val failed = mutableListOf<String>()
    val needsApproval = mutableListOf<Pair<DownloadEntry, Uri>>()
    for (entry in entries) {
        if (entry.id.startsWith("torrent:")) {
            TorrentDownloadService.delete(context, entry.id.removePrefix("torrent:"))
            deletedCount++
            continue
        }
        val deleted = deleteDownloadedFile(context, entry)
        if (deleted) {
            deletedCount++
            repository.removeDownloadFromHistory(entry.id)
        } else {
            val mediaUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                findMediaStoreDeleteUri(context, entry)
            } else null
            if (mediaUri != null) {
                needsApproval += entry to mediaUri
            } else {
                repository.removeDownloadFromHistory(entry.id)
                deletedCount++
            }
        }
    }

    if (needsApproval.isNotEmpty()) {
        val request = runCatching {
            MediaStore.createDeleteRequest(context.contentResolver, needsApproval.map { it.second }.distinct())
        }.getOrNull()
        if (request != null) {
            pendingMediaStoreDelete = PendingMediaStoreDelete(
                entries = needsApproval.map { it.first }.distinctBy { it.id },
                alreadyDeletedCount = deletedCount,
                failedFileNames = failed.toList(),
            )
            _downloadDeleteApproval.value = DownloadDeleteApprovalRequest(
                requestId = ++downloadDeleteApprovalSequence,
                intentSender = request.intentSender,
            )
            if (deletedCount > 0) {
                _downloadMessage.value = "Deleted $deletedCount ${if (deletedCount == 1) "file" else "files"}. Confirm Android's prompt to finish."
            }
            return
        }
        needsApproval.forEach { repository.removeDownloadFromHistory(it.first.id); deletedCount++ }
    }
    _downloadMessage.value = when {
        failed.isEmpty() -> "Deleted $deletedCount ${if (deletedCount == 1) "file" else "files"} from this device."
        deletedCount == 0 -> "Couldn't delete ${failed.take(2).joinToString()}. They remain in download history."
        else -> "Deleted $deletedCount files. Couldn't delete ${failed.take(2).joinToString()}."
    }
}

internal fun BrowserViewModel.coordinateDeleteDownloadedFile(context: Context, entry: DownloadEntry): Boolean {
    val resolver = context.contentResolver
    val uri = runCatching { Uri.parse(entry.uri) }.getOrNull()

    val deletedByUri = if (uri == null) false else when (uri.scheme?.lowercase(Locale.ROOT)) {
        "file" -> runCatching { uri.path?.let(::File)?.delete() == true }.getOrDefault(false)
        "content" -> {
            val isMediaStoreItemUri = uri.authority != "media" || uri.lastPathSegment?.toLongOrNull() != null
            if (!isMediaStoreItemUri) false else {
                val deletedAsDocument = if (DocumentsContract.isDocumentUri(context, uri)) {
                    runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
                } else false
                deletedAsDocument || runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)
            }
        }
        else -> false
    }
    if (deletedByUri) return true

    val possiblePaths = listOfNotNull(
        entry.uri.takeIf { uri?.scheme == null },
        uri?.path,
        entry.storageLocation.takeIf { it.startsWith("/") },
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Espium/${DownloadFileManager.espiumDownloadFolder(entry.mimeType, entry.fileName)}/${entry.fileName}").absolutePath,
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), entry.fileName).absolutePath,
    )
    for (path in possiblePaths) {
        val f = File(path)
        if (f.exists()) {
            val deleted = runCatching { f.delete() }.getOrDefault(false)
            if (deleted) return true
        }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val mediaStoreUri = findMediaStoreDeleteUri(context, entry)
        if (mediaStoreUri != null) {
            return runCatching { context.contentResolver.delete(mediaStoreUri, null, null) > 0 }
                .getOrDefault(false)
        }
    }
    return false
}

internal fun BrowserViewModel.coordinateFindMediaStoreDeleteUri(context: Context, entry: DownloadEntry): Uri? {
    val storedUri = runCatching { Uri.parse(entry.uri) }.getOrNull()
    if (storedUri?.scheme == "content" && storedUri.authority == "media" &&
        storedUri.lastPathSegment?.toLongOrNull() != null
    ) {
        val storedItemExists = runCatching {
            context.contentResolver.query(storedUri, arrayOf(MediaStore.Downloads._ID), null, null, null)
                ?.use { it.moveToFirst() }
        }.getOrNull()
        if (storedItemExists != false) return storedUri
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !DownloadFileManager.isEspiumDownloadsEntry(entry)) return null

    return runCatching {
        val relativeLocation = entry.storageLocation.trimEnd('/')
            .removePrefix("Downloads/")
        val exactRelativePath = relativeLocation
            .takeIf { it.startsWith("Espium/") }
            ?.let { "${Environment.DIRECTORY_DOWNLOADS}/${it.trimEnd('/')}/" }
        val selection = if (exactRelativePath != null) {
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?"
        } else {
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
        }
        val args = if (exactRelativePath != null) {
            arrayOf(entry.fileName, exactRelativePath)
        } else {
            arrayOf(entry.fileName, "${Environment.DIRECTORY_DOWNLOADS}/Espium/%")
        }
        val projection = arrayOf(MediaStore.Downloads._ID)
        context.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            "${MediaStore.Downloads.DATE_ADDED} DESC",
        )?.use { cursor ->
            // Duplicate names are possible. Never guess which matching file belongs to this row.
            if (!cursor.moveToFirst()) return@runCatching null
            val id = cursor.getLong(0)
            if (cursor.moveToNext()) return@runCatching null
            Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id.toString())
        }
    }.getOrNull()
}
