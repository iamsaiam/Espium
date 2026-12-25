package com.aroet.espium.download

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.aroet.espium.browser.BrowserViewModel
import com.aroet.espium.browser.DownloadForegroundService
import com.aroet.espium.browser.DownloadRuntime
import com.aroet.espium.browser.MediaAudioTranscoder
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.audioStageProgressPercent
import com.aroet.espium.data.networkStageProgressPercent
import com.aroet.espium.download.DownloadFileManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

private const val MULTIPART_MIN_BYTES = 1L * 1024L * 1024L
private const val MAX_MULTIPART_PARTS = 16
private val CONTENT_RANGE_REGEX = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)", RegexOption.IGNORE_CASE)

private data class RangeProbe(val supported: Boolean, val totalBytes: Long, val etag: String, val lastModified: String)
private data class ParsedContentRange(val start: Long, val end: Long, val total: Long)

private fun validateResumeContentRange(
    value: String?,
    requestedOffset: Long,
    responseLength: Long,
    knownTotal: Long,
): ParsedContentRange {
    val match = CONTENT_RANGE_REGEX.matchEntire(value.orEmpty())
        ?: throw java.io.IOException("Server returned HTTP 206 without a valid Content-Range")
    val start = match.groupValues[1].toLongOrNull()
        ?: throw java.io.IOException("Server returned an invalid Content-Range start")
    val end = match.groupValues[2].toLongOrNull()
        ?: throw java.io.IOException("Server returned an invalid Content-Range end")
    val total = match.groupValues[3].toLongOrNull() ?: -1L
    if (start != requestedOffset) throw java.io.IOException("Server resumed at the wrong byte offset")
    if (end < start || (total > 0L && end >= total)) throw java.io.IOException("Server returned an invalid byte range")
    val rangeLength = try { Math.addExact(Math.subtractExact(end, start), 1L) }
        catch (_: ArithmeticException) { throw java.io.IOException("Server returned an oversized byte range") }
    if (responseLength >= 0L && responseLength != rangeLength) {
        throw java.io.IOException("Server returned a byte range with an inconsistent Content-Length")
    }
    if (knownTotal > 0L && total > 0L && total != knownTotal) {
        throw java.io.IOException("The file size changed while the download was paused")
    }
    return ParsedContentRange(start, end, total)
}

internal suspend fun BrowserViewModel.transferDirectDownload(
        original: DownloadEntry,
        fallbackStream: InputStream?,
        mediaStorePending: Boolean,
    ) {
        val context = getApplication<Application>()
        val task = original.copy(
            status = DownloadStatus.DOWNLOADING,
            errorMessage = "",
            progressPercent = if (original.audioConversionBitrateKbps > 0) original.progressPercent.coerceAtMost(80) else original.progressPercent,
        )
        val partFile = File(task.temporaryPath)
        partFile.parentFile?.mkdirs()
        checkAvailableDiskSpace(partFile, task.totalBytes.takeIf { it > 0L } ?: 20L * 1024L * 1024L)
        val offset = partFile.takeIf { it.exists() }?.length() ?: 0L
        val parallelDownloadingEnabled = context.getSharedPreferences("browser_download_settings", Application.MODE_PRIVATE)
            .getBoolean("parallel_downloads", true)
        var responseBody: InputStream? = null
        var append = offset > 0L
        var total = task.totalBytes
        var supportsRanges = task.supportsResume
        var etag = task.etag
        var lastModified = task.lastModified
        var useGeckoForResume = task.useGeckoForResume
        var segmentCount = task.segmentCount
        var call: okhttp3.Call? = null
        val sourceAlreadyComplete = task.audioConversionBitrateKbps > 0 && task.totalBytes > 0L &&
            partFile.isFile && partFile.length() == task.totalBytes
        var multipartDone = sourceAlreadyComplete
        try {
            repository.upsertDownloadTask(task)
            // Only split downloads after the server proves it honors byte ranges.
            if (!multipartDone && task.segmentCount > 1) {
                total = task.totalBytes
                runMultipartDownload(task, total, etag, lastModified)
                mergeSegments(task, total)
                multipartDone = true
                supportsRanges = true
            } else if (!multipartDone && parallelDownloadingEnabled && offset == 0L && (task.totalBytes <= 0L || task.totalBytes >= MULTIPART_MIN_BYTES)) {
                val probe = runCatching { probeGeckoRanges(task) }
                    .getOrDefault(RangeProbe(false, -1L, "", ""))
                if (probe.supported && probe.totalBytes >= MULTIPART_MIN_BYTES) {
                    total = probe.totalBytes
                    etag = probe.etag.ifBlank { etag }
                    lastModified = probe.lastModified.ifBlank { lastModified }
                    val count = multipartPartCount(total)
                    segmentCount = count
                    repository.upsertDownloadTask(task.copy(
                        status = DownloadStatus.DOWNLOADING,
                        totalBytes = total,
                        supportsResume = true,
                        etag = etag,
                        lastModified = lastModified,
                        segmentCount = count,
                        useGeckoForResume = true,
                    ))
                    fallbackStream?.close()
                    useGeckoForResume = true
                    runMultipartDownload(task.copy(segmentCount = count), total, etag, lastModified)
                    mergeSegments(task.copy(segmentCount = count), total)
                    multipartDone = true
                    supportsRanges = true
                }
            }
            if (!multipartDone) {
                if (fallbackStream != null && offset == 0L) {
                    responseBody = fallbackStream
                    append = false
                    useGeckoForResume = true
                } else try {
                    val requestBuilder = Request.Builder().url(task.sourceUrl).header("Accept-Encoding", "identity")
                    if (task.requestReferer.isNotBlank()) requestBuilder.header("Referer", task.requestReferer)
                    applyRequestHeadersFromJson(requestBuilder, task.requestHeadersJson)
                    if (offset > 0L) {
                        requestBuilder.header("Range", "bytes=$offset-")
                        when {
                            etag.isNotBlank() -> requestBuilder.header("If-Range", etag)
                            lastModified.isNotBlank() -> requestBuilder.header("If-Range", lastModified)
                        }
                    }
                    call = downloadHttpClient.newCall(requestBuilder.build())
                    registerDownloadCall(task.id, call)
                    val response = call.execute()
                    if (!response.isSuccessful) {
                        response.close()
                        throw java.io.IOException("Server returned HTTP ${response.code}")
                    }
                    val receivedMime = response.header("Content-Type")?.substringBefore(';')?.trim().orEmpty()
                    if (receivedMime.equals("text/html", true) && !task.mimeType.equals("text/html", true)) {
                        response.close()
                        throw java.io.IOException("Server returned a web page instead of the requested file")
                    }
                    val responseLength = response.body.contentLength()
                    try {
                        when (response.code) {
                            206 -> {
                                if (offset <= 0L) throw java.io.IOException("Server returned a partial response without a requested range")
                                val range = validateResumeContentRange(
                                    response.header("Content-Range"), offset, responseLength, task.totalBytes,
                                )
                                append = true
                                total = range.total.takeIf { it > 0L } ?: task.totalBytes.takeIf { it > 0L } ?: -1L
                            }
                            200 -> {
                                append = false
                                if (offset > 0L) partFile.delete()
                                total = responseLength.takeIf { it >= 0L }
                                    ?: task.totalBytes.takeIf { it > 0L } ?: -1L
                            }
                            else -> throw java.io.IOException("Server returned unexpected HTTP ${response.code} for a file download")
                        }
                    } catch (error: Exception) {
                        response.close()
                        throw error
                    }
                    supportsRanges = response.code == 206 || response.header("Accept-Ranges").equals("bytes", true)
                    etag = response.header("ETag") ?: etag
                    lastModified = response.header("Last-Modified") ?: lastModified
                    responseBody = response.body.byteStream()
                } catch (error: Exception) {
                    currentCoroutineContext().ensureActive()
                    call?.let { unregisterDownloadCall(task.id, it) }
                    if (fallbackStream != null && offset == 0L) {
                        responseBody = fallbackStream
                        append = false
                        useGeckoForResume = true
                    } else if (offset > 0L && task.useGeckoForResume) {
                        val geckoResponse = fetchGeckoRange(task, "bytes=$offset-")
                        if (geckoResponse.statusCode !in 200..299) {
                            geckoResponse.body?.close()
                            throw java.io.IOException("Server returned HTTP ${geckoResponse.statusCode}")
                        }
                        val responseLength = geckoResponse.headers.entries.firstOrNull { it.key.equals("content-length", true) }?.value?.toLongOrNull() ?: -1L
                        when (geckoResponse.statusCode) {
                            206 -> {
                                val rangeHeader = geckoResponse.headers.entries.firstOrNull { it.key.equals("content-range", true) }?.value
                                try {
                                    val range = validateResumeContentRange(rangeHeader, offset, responseLength, task.totalBytes)
                                    append = true
                                    total = range.total.takeIf { it > 0L } ?: task.totalBytes.takeIf { it > 0L } ?: -1L
                                } catch (error: Exception) {
                                    geckoResponse.body?.close()
                                    throw error
                                }
                            }
                            200 -> {
                                append = false
                                partFile.delete()
                                total = responseLength.takeIf { it >= 0L }
                                    ?: task.totalBytes.takeIf { it > 0L } ?: -1L
                            }
                            else -> {
                                geckoResponse.body?.close()
                                throw java.io.IOException("Server returned unexpected HTTP ${geckoResponse.statusCode} for a file download")
                            }
                        }
                        supportsRanges = append || geckoResponse.headers.entries.any { it.key.equals("accept-ranges", true) && it.value.equals("bytes", true) }
                        etag = geckoResponse.headers.entries.firstOrNull { it.key.equals("etag", true) }?.value ?: etag
                        lastModified = geckoResponse.headers.entries.firstOrNull { it.key.equals("last-modified", true) }?.value ?: lastModified
                        responseBody = geckoResponse.body
                    } else throw error
                }
            }

            if (!multipartDone) {
                val input = responseBody ?: throw java.io.IOException("Download response had no file data")
                input.use { source ->
                    FileOutputStream(partFile, append).use { sink ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = if (append) offset else 0L
                        var lastUpdate = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = source.read(buffer)
                            if (count < 0) break
                            sink.write(buffer, 0, count)
                            copied += count
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastUpdate >= 400L) {
                                repository.upsertDownloadTask(task.copy(
                                    sizeBytes = copied,
                                    totalBytes = total,
                                    status = DownloadStatus.DOWNLOADING,
                                    progressPercent = if (task.audioConversionBitrateKbps > 0 && total > 0L) {
                                        task.networkStageProgressPercent((copied * 100L / total).toInt())
                                    } else task.progressPercent,
                                    supportsResume = supportsRanges,
                                    etag = etag,
                                    lastModified = lastModified,
                                    useGeckoForResume = useGeckoForResume,
                                ))
                                DownloadForegroundService.update(context, task.id, task.fileName, copied, total)
                                lastUpdate = now
                            }
                        }
                        repository.upsertDownloadTask(task.copy(
                            sizeBytes = copied,
                            totalBytes = total,
                            status = DownloadStatus.DOWNLOADING,
                            progressPercent = if (task.audioConversionBitrateKbps > 0 && total > 0L) {
                                task.networkStageProgressPercent((copied * 100L / total).toInt())
                            } else task.progressPercent,
                            supportsResume = supportsRanges,
                            etag = etag,
                            lastModified = lastModified,
                            useGeckoForResume = useGeckoForResume,
                        ))
                    }
                }
            }
            val downloadedSize = partFile.length()
            if (total > 0L && downloadedSize != total) {
                throw java.io.IOException("Download ended at $downloadedSize bytes; expected $total bytes")
            }
            var outputFile = partFile
            if (task.audioConversionBitrateKbps > 0) {
                val audioFile = File("${task.temporaryPath}.audio.m4a")
                audioFile.delete()
                val converting = task.copy(
                    sizeBytes = downloadedSize,
                    totalBytes = downloadedSize,
                    status = DownloadStatus.CONVERTING_AUDIO,
                    progressPercent = 80,
                    supportsResume = supportsRanges,
                    etag = etag,
                    lastModified = lastModified,
                    useGeckoForResume = useGeckoForResume,
                )
                repository.upsertDownloadTask(converting)
                DownloadForegroundService.update(context, task.id, "Converting audio · ${task.fileName}", 80L, 100L)
                MediaAudioTranscoder.transcode(partFile, audioFile, task.audioConversionBitrateKbps) { progress ->
                    val mappedProgress = task.audioStageProgressPercent(progress)
                    repository.upsertDownloadTask(converting.copy(progressPercent = mappedProgress))
                    DownloadForegroundService.update(
                        context,
                        task.id,
                        "Converting audio · ${task.fileName}",
                        mappedProgress.toLong(),
                        100L,
                    )
                }
                outputFile = audioFile
            }
            val resolver = context.contentResolver
            val targetUri = Uri.parse(task.uri)
            if (targetUri.scheme == "file") {
                val targetFile = File(targetUri.path ?: throw java.io.IOException("Invalid file destination"))
                requireAvailableStorage(targetFile.parentFile?.absolutePath ?: targetFile.absolutePath, outputFile.length())
            } else if (mediaStorePending || DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation)) {
                requireAvailableStorage(android.os.Environment.getExternalStorageDirectory().absolutePath, outputFile.length())
            }
            val target = if (targetUri.scheme == "file") {
                FileOutputStream(File(targetUri.path ?: throw java.io.IOException("Invalid file destination")))
            } else resolver.openOutputStream(targetUri, "w")
                ?: throw java.io.IOException("Could not open the selected save location")
            val copiedBytes = copyFileToOutputCancellable(outputFile, target)
            require(copiedBytes == outputFile.length()) { "The converted file couldn't be fully written to the save location." }
            if ((mediaStorePending || DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation)) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(targetUri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
            val completed = task.copy(
                mimeType = if (task.audioConversionBitrateKbps > 0) "audio/mp4" else task.mimeType,
                sizeBytes = outputFile.length(),
                totalBytes = outputFile.length(),
                status = DownloadStatus.COMPLETED,
                progressPercent = 100,
                supportsResume = supportsRanges,
                etag = etag,
                lastModified = lastModified,
                useGeckoForResume = useGeckoForResume,
            )
            if (!task.privateMode) repository.recordDownload(completed)
            repository.removeDownloadTask(task.id)
            partFile.delete()
            if (task.audioConversionBitrateKbps > 0) outputFile.delete()
            deleteSegments(task)
            _downloadMessage.value = "Saved ${task.fileName} to Downloads."
        } catch (cancelled: CancellationException) {
            if (task.audioConversionBitrateKbps > 0) File("${task.temporaryPath}.audio.m4a").delete()
            val currentSize = currentDownloadedBytes(task.copy(segmentCount = segmentCount))
            val currentTask = repository.getDownloadTask(task.id) ?: task
            persistCancelledDownload(currentTask.copy(
                sizeBytes = currentSize,
                totalBytes = total,
                status = DownloadStatus.PAUSED,
                supportsResume = supportsRanges,
                etag = etag,
                lastModified = lastModified,
                segmentCount = segmentCount,
                useGeckoForResume = useGeckoForResume,
            ))
            throw cancelled
        } catch (error: Exception) {
            if (task.audioConversionBitrateKbps > 0) File("${task.temporaryPath}.audio.m4a").delete()
            val currentSize = currentDownloadedBytes(task.copy(segmentCount = segmentCount))
            if (!currentCoroutineContext().isActive) {
                val currentTask = repository.getDownloadTask(task.id) ?: task
                persistCancelledDownload(currentTask.copy(
                    sizeBytes = currentSize,
                    totalBytes = total,
                    status = DownloadStatus.PAUSED,
                    supportsResume = supportsRanges,
                    etag = etag,
                    lastModified = lastModified,
                    segmentCount = segmentCount,
                    useGeckoForResume = useGeckoForResume,
                ))
                throw CancellationException("Download paused").apply { initCause(error) }
            }
            val currentTask = repository.getDownloadTask(task.id) ?: task
            persistCancelledDownload(currentTask.copy(
                sizeBytes = currentSize,
                totalBytes = total,
                status = DownloadStatus.FAILED,
                supportsResume = supportsRanges,
                etag = etag,
                lastModified = lastModified,
                segmentCount = segmentCount,
                useGeckoForResume = useGeckoForResume,
                errorMessage = error.message ?: "Download failed",
            ))
            throw error
        } finally {
            responseBody?.let { runCatching { it.close() }; unregisterDownloadBody(task.id, it) }
            if (fallbackStream !== responseBody) fallbackStream?.let {
                runCatching { it.close() }
                unregisterDownloadBody(task.id, it)
            }
            DownloadRuntime.calls.remove(task.id)
        }
    }

private suspend fun BrowserViewModel.probeGeckoRanges(task: DownloadEntry): RangeProbe {
        val response = fetchGeckoRange(task, "bytes=0-0")
        try {
            val contentRange = response.headers.entries.firstOrNull { it.key.equals("content-range", true) }?.value.orEmpty()
            val total = CONTENT_RANGE_REGEX.matchEntire(contentRange)?.groupValues?.getOrNull(3)
                ?.toLongOrNull() ?: -1L
            val body = response.body ?: return RangeProbe(false, -1L, "", "")
            body.use { it.read() }
            return RangeProbe(
                supported = response.statusCode == 206 && total > 0L,
                totalBytes = total,
                etag = response.headers.entries.firstOrNull { it.key.equals("etag", true) }?.value.orEmpty(),
                lastModified = response.headers.entries.firstOrNull { it.key.equals("last-modified", true) }?.value.orEmpty(),
            )
        } finally {
            response.body?.let { runCatching { it.close() } }
        }
    }

private suspend fun BrowserViewModel.runMultipartDownload(task: DownloadEntry, totalBytes: Long, etag: String, lastModified: String) = coroutineScope {
        require(totalBytes > 0L) { "Server did not provide a known file size" }
        val count = task.segmentCount.coerceIn(2, MAX_MULTIPART_PARTS)
        val progressMutex = Mutex()
        (0 until count).map { index ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                val start = totalBytes * index / count
                val end = totalBytes * (index + 1) / count - 1L
                val segment = segmentFile(task, index)
                segment.parentFile?.mkdirs()
                var downloaded = segment.takeIf { it.exists() }?.length() ?: 0L
                if (downloaded > end - start + 1L) {
                    segment.delete()
                    downloaded = 0L
                }
                if (downloaded == end - start + 1L) return@async
                val rangeStart = start + downloaded
                val rangeHeader = "bytes=$rangeStart-$end"
                val response = fetchGeckoRange(task.copy(etag = etag, lastModified = lastModified), rangeHeader)
                try {
                    if (response.statusCode != 206) throw java.io.IOException("Server rejected multipart range $index")
                    val receivedRange = response.headers.entries.firstOrNull { it.key.equals("content-range", true) }?.value.orEmpty()
                    val expected = "bytes $rangeStart-$end/$totalBytes"
                    if (!receivedRange.equals(expected, true)) throw java.io.IOException("Server returned an unexpected byte range")
                    val stream = response.body ?: throw java.io.IOException("Range response had no file data")
                    registerDownloadBody(task.id, stream)
                    stream.use { input ->
                        FileOutputStream(segment, downloaded > 0L).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var lastUpdate = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - lastUpdate > 500L) {
                                    progressMutex.withLock {
                                        val current = currentDownloadedBytes(task)
                                        repository.upsertDownloadTask(task.copy(
                                            sizeBytes = current,
                                            totalBytes = totalBytes,
                                            status = DownloadStatus.DOWNLOADING,
                                            progressPercent = if (task.audioConversionBitrateKbps > 0) {
                                                task.networkStageProgressPercent((current * 100L / totalBytes).toInt())
                                            } else task.progressPercent,
                                            supportsResume = true,
                                            etag = etag,
                                            lastModified = lastModified,
                                            segmentCount = count,
                                            useGeckoForResume = true,
                                        ))
                                        DownloadForegroundService.update(getApplication(), task.id, task.fileName, current, totalBytes)
                                    }
                                    lastUpdate = now
                                }
                            }
                        }
                    }
                    if (segment.length() != end - start + 1L) throw java.io.IOException("Multipart segment was incomplete")
                } finally {
                    response.body?.let { runCatching { it.close() } }
                    response.body?.let { unregisterDownloadBody(task.id, it) }
                }
            }
        }.awaitAll()
    }

private fun BrowserViewModel.mergeSegments(task: DownloadEntry, totalBytes: Long) {
        val destination = File(task.temporaryPath)
        destination.parentFile?.mkdirs()
        FileOutputStream(destination, false).use { output ->
            repeat(task.segmentCount.coerceIn(2, MAX_MULTIPART_PARTS)) { index ->
                val segment = segmentFile(task, index)
                segment.inputStream().use { it.copyTo(output) }
            }
        }
        if (destination.length() != totalBytes) throw java.io.IOException("Merged file size did not match the server")
    }

private fun BrowserViewModel.segmentFile(task: DownloadEntry, index: Int) = File("${task.temporaryPath}.part.$index")

internal fun BrowserViewModel.deleteSegments(task: DownloadEntry) {
        repeat(task.segmentCount.coerceIn(1, MAX_MULTIPART_PARTS)) { segmentFile(task, it).delete() }
    }

private fun BrowserViewModel.currentDownloadedBytes(task: DownloadEntry): Long = if (task.segmentCount > 1) {
        (0 until task.segmentCount.coerceAtMost(MAX_MULTIPART_PARTS)).sumOf { segmentFile(task, it).length() }
    } else File(task.temporaryPath).takeIf { it.exists() }?.length() ?: 0L

private fun BrowserViewModel.multipartPartCount(totalBytes: Long): Int = when {
        totalBytes >= 256L * 1024L * 1024L -> 16
        totalBytes >= 128L * 1024L * 1024L -> 8
        totalBytes >= 32L * 1024L * 1024L -> 4
        else -> 2
    }
