package com.aroet.espium.browser

import android.net.Uri
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.TorrentDownloadEntry

/** Browser-facing download actions and state publication. */
internal fun BrowserViewModel.coordinateCompleteBrowserFilePrompt(id: String, uris: List<Uri>) {
    val pending = pendingBrowserFilePrompt?.takeIf { it.state.id == id } ?: return
    pendingBrowserFilePrompt = null
    _browserFilePrompt.value = null
    if (uris.isEmpty()) {
        pending.result.complete(pending.prompt.dismiss())
    } else {
        val selected = if (pending.state.multiple) uris else uris.take(1)
        pending.result.complete(pending.prompt.confirm(getApplication(), selected.toTypedArray()))
    }
}

internal fun BrowserViewModel.coordinateDismissDownloadMessage() {
    _downloadMessage.value = null
}

internal fun BrowserViewModel.coordinatePublishDownloads() {
    _downloads.value = (activeDownloadEntries + completedDownloadEntries + torrentDownloadEntries)
        .distinctBy { it.id }
        .sortedByDescending { it.downloadedAt }
}

internal fun BrowserViewModel.coordinateAddTorrentMagnet(magnet: String) {
    runCatching { TorrentDownloadService.addMagnet(getApplication(), magnet) }
        .onSuccess { requestOpenDownloads("torrent") }
        .onFailure { _downloadMessage.value = it.message ?: "Couldn't start torrent download." }
}

internal fun BrowserViewModel.coordinateConsumeOpenDownloadsRequest(request: Long) {
    if (request != 0L && _openDownloadsRequest.value?.id == request) {
        _openDownloadsRequest.value = null
    }
}

internal fun BrowserViewModel.coordinateAddTorrentFile(uri: Uri) {
    runCatching { TorrentDownloadService.addTorrentFile(getApplication(), uri) }
        .onFailure { _downloadMessage.value = it.message ?: "Couldn't open this torrent file." }
}

internal fun BrowserViewModel.coordinateToDownloadEntry(entry: TorrentDownloadEntry): DownloadEntry = DownloadEntry(
    id = "torrent:${entry.id}",
    fileName = entry.name,
    mimeType = "application/x-bittorrent",
    uri = "file://${entry.saveDirectory}",
    storageLocation = "App storage/Download/Espium/Torrents",
    sourceUrl = entry.sourceUri,
    sizeBytes = entry.downloadedBytes,
    downloadedAt = entry.createdAt,
    status = entry.status,
    totalBytes = entry.totalBytes,
    temporaryPath = entry.torrentFilePath,
    errorMessage = entry.errorMessage,
)
