package com.aroet.espium.download

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.aroet.espium.browser.BrowserViewModel
import com.aroet.espium.browser.BoundedMediaInputStream
import com.aroet.espium.browser.DashSidxParser
import com.aroet.espium.browser.DownloadForegroundService
import com.aroet.espium.browser.DownloadRuntime
import com.aroet.espium.browser.HlsAes128
import com.aroet.espium.browser.HlsLivePlaylistCursor
import com.aroet.espium.browser.HlsLivePlaylistParser
import com.aroet.espium.browser.HlsLivePlaylistPairing
import com.aroet.espium.browser.HlsLivePlaylistSnapshot
import com.aroet.espium.browser.HlsLiveSegmentStore
import com.aroet.espium.browser.liveRecordingOutcome
import com.aroet.espium.browser.liveRecordingTailError
import com.aroet.espium.browser.HlsMediaPlaylist
import com.aroet.espium.browser.HlsPlaylistParser
import com.aroet.espium.browser.MediaAudioTranscoder
import com.aroet.espium.browser.MediaResource
import com.aroet.espium.browser.MediaTrackMuxer
import com.aroet.espium.browser.ResourceRangeState
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.audioStageProgressPercent
import com.aroet.espium.data.networkStageProgressPercent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale

internal data class HlsSegmentFilePlan(
        val mediaResource: MediaResource,
        val mediaIndex: Int,
        val initializationIndex: Int?,
    )

internal suspend fun BrowserViewModel.transferHlsDownloadEngine(original: DownloadEntry, mediaStorePending: Boolean) {
        val mode = runCatching { org.json.JSONObject(original.sourceUrl).optString("mode") }.getOrDefault("")
        if (mode == "live") {
            require(original.audioConversionBitrateKbps == 0) {
                "Audio-only conversion isn't available for live HLS streams."
            }
            transferLiveHlsRecording(original, mediaStorePending)
            return
        }
        val task = original.copy(status = DownloadStatus.DOWNLOADING, errorMessage = "", progressPercent = 0)
        var trackedTask = task
        val base = File(task.temporaryPath)
        val convertedAudioFile = File("${base.absolutePath}.audio.m4a")
        base.parentFile?.mkdirs()
        checkAvailableDiskSpace(base, task.totalBytes.takeIf { it > 0L } ?: (50L * 1024L * 1024L))
        try {
            repository.upsertDownloadTask(task)
            val savedPlan = runCatching { org.json.JSONObject(task.sourceUrl) }.getOrNull()
            val videoUrl = savedPlan?.optString("video")?.takeIf(String::isNotBlank) ?: task.sourceUrl
            val audioUrl = savedPlan?.optString("audio")?.takeIf(String::isNotBlank)
            val audioOnly = savedPlan?.optBoolean("audioOnly", false) == true
            val referer = savedPlan?.optString("page")?.takeIf(String::isNotBlank) ?: videoUrl
            suspend fun loadPlaylist(url: String, isAudio: Boolean): String {
                val response = fetchGeckoResource(url, task.privateMode, referer, requestHeadersJson = task.requestHeadersJson)
                val body = response.body
                if (response.statusCode !in 200..299) {
                    body?.close()
                    val name = if (isAudio) "Audio playlist" else "Playlist"
                    throw java.io.IOException("$name returned HTTP ${response.statusCode}")
                }
                val input = body ?: throw java.io.IOException(
                    if (isAudio) "Audio playlist has no data" else "Variant playlist has no data",
                )
                return readBoundedMediaManifest(input)
            }
            // Fetch paired tracks together; waiting on both serially adds an avoidable CDN round trip.
            val (playlistText, audioText) = coroutineScope {
                val videoPlaylist = async(kotlinx.coroutines.Dispatchers.IO) {
                    loadPlaylist(videoUrl, isAudio = false)
                }
                val audioPlaylist = audioUrl?.let { url ->
                    async(kotlinx.coroutines.Dispatchers.IO) { loadPlaylist(url, isAudio = true) }
                }
                videoPlaylist.await() to audioPlaylist?.await()
            }
            val playlist = parseHlsMediaPlaylist(playlistText, videoUrl).requireCompleteForDownload()
            val manifestTexts = mutableListOf(playlistText)
            val audioPlaylist = audioText?.let { text ->
                manifestTexts += text
                parseHlsMediaPlaylist(text, audioUrl.orEmpty()).requireCompleteForDownload()
            }
            val resources = mutableListOf<MediaResource>()
            val initializationIndexes = mutableMapOf<String, Int>()
            fun planTrack(track: HlsMediaPlaylist): List<HlsSegmentFilePlan> = track.segments.map { media ->
                val initialization = media.initializationResource ?: track.initializationResource
                val initializationIndex = initialization?.let { init ->
                    val identity = liveHlsInitializationIdentity(init, media.sequenceNumber)
                    initializationIndexes.getOrPut(identity) {
                        resources += init
                        resources.lastIndex
                    }
                }
                val mediaIndex = resources.size
                resources += media.copy(initializationResource = null)
                HlsSegmentFilePlan(media, mediaIndex, initializationIndex)
            }
            val videoPlans = if (audioOnly) emptyList() else planTrack(playlist)
            val audioPlans = if (audioOnly) planTrack(playlist) else audioPlaylist?.let(::planTrack).orEmpty()
            val manifestReset = reconcileChunkManifest(task, "hls", fingerprintManifests(manifestTexts))
            trackedTask = task.copy(
                totalBytes = -1L,
                segmentCount = resources.size,
                sizeBytes = if (manifestReset) 0L else downloadedHlsBytes(task),
                progressPercent = task.networkStageProgressPercent(
                    if (manifestReset) 0 else hlsProgress(task).coerceAtMost(99),
                ),
            )
            val progressMutex = Mutex()
            val completedCount = java.util.concurrent.atomic.AtomicInteger(
                resources.indices.count { hlsSegmentFile(task, it).exists() },
            )
            repository.upsertDownloadTask(trackedTask)
            coroutineScope {
                resources.indices.chunked(hlsMaxParallelSegments).forEach { batch ->
                    batch.map { index ->
                        async(kotlinx.coroutines.Dispatchers.IO) {
                            val segment = hlsSegmentFile(task, index)
                            if (segment.exists()) return@async
                            val temporary = File("${segment.absolutePath}.part")
                            val resource = resources[index]
                            if (resource.keyUrl != null) temporary.delete()
                            val rangeState = prepareResourceRange(resource, temporary)
                            if (resource.rangeLength != null && rangeState.existingBytes == resource.rangeLength) {
                                if (!temporary.renameTo(segment)) throw java.io.IOException("Couldn't finish HLS segment $index")
                                val done = completedCount.incrementAndGet()
                                progressMutex.withLock {
                                    repository.upsertDownloadTask(trackedTask.copy(
                                        sizeBytes = downloadedHlsBytes(task), totalBytes = -1L,
                                        segmentCount = resources.size,
                                        progressPercent = task.networkStageProgressPercent((done * 100 / resources.size).coerceAtMost(99)),
                                        status = DownloadStatus.DOWNLOADING,
                                    ))
                                    DownloadForegroundService.update(getApplication(), task.id, task.fileName, downloadedHlsBytes(task), -1L)
                                }
                                return@async
                            }
                            for (attempt in 0..2) {
                                try {
                                    val response = fetchGeckoResource(resource.url, task.privateMode, referer, rangeState.requestHeader, requestHeadersJson = task.requestHeadersJson)
                                    val stream = response.body ?: throw java.io.IOException("HLS segment $index has no data")
                                    if (response.statusCode !in 200..299) {
                                        stream.close()
                                        throw java.io.IOException("HLS segment $index returned HTTP ${response.statusCode}")
                                    }
                                    if (rangeState.requestHeader != null && response.statusCode !in setOf(200, 206)) {
                                        stream.close()
                                        throw java.io.IOException("Server didn't honor the HLS byte range")
                                    }
                                    if (response.statusCode == 206) {
                                        try {
                                            verifyPartialContentRange(response, rangeState, resource.rangeLength)
                                        } catch (error: Exception) {
                                            stream.close()
                                            throw error
                                        }
                                    }
                                    registerDownloadBody(task.id, stream)
                                    var completed = false
                                    try {
                                        stream.use { input ->
                                            if (rangeState.requestHeader != null && response.statusCode == 200) skipFully(input, rangeState.absoluteStart)
                                            val key = resource.keyUrl?.let { fetchHlsKey(it, task.privateMode, referer, requestHeadersJson = task.requestHeadersJson) }
                                            val boundedRangeInput = rangeState.remainingBytes?.let { remainingBytes ->
                                                BoundedMediaInputStream(input, remainingBytes)
                                            }
                                            val decrypted = if (key != null) {
                                                HlsAes128.decryptingStream(boundedRangeInput ?: input, key, resource.iv ?: ByteArray(16))
                                            } else boundedRangeInput ?: input
                                            java.io.FileOutputStream(temporary, rangeState.append).use { output ->
                                                val buffer = ByteArray(64 * 1024)
                                                var remaining = rangeState.remainingBytes.takeIf { key == null }
                                                while (true) {
                                                    currentCoroutineContext().ensureActive()
                                                    if (remaining == 0L) break
                                                    val requested = remaining?.let { minOf(buffer.size.toLong(), it).toInt() } ?: buffer.size
                                                    val count = decrypted.read(buffer, 0, requested)
                                                    if (count < 0) break
                                                    output.write(buffer, 0, count)
                                                    if (remaining != null) remaining -= count
                                                }
                                                require(remaining == null || remaining == 0L) { "HLS byte range ended early" }
                                            }
                                            require(boundedRangeInput == null || boundedRangeInput.bytesRemaining == 0L) {
                                                "HLS byte range ended before the requested resource range was complete."
                                            }
                                        }
                                        if (!temporary.renameTo(segment)) throw java.io.IOException("Couldn't store HLS segment $index")
                                        completed = true
                                        val done = completedCount.incrementAndGet()
                                        progressMutex.withLock {
                                            repository.upsertDownloadTask(trackedTask.copy(
                                                sizeBytes = downloadedHlsBytes(task), totalBytes = -1L,
                                                segmentCount = resources.size,
                                                progressPercent = task.networkStageProgressPercent((done * 100 / resources.size).coerceAtMost(99)),
                                                status = DownloadStatus.DOWNLOADING,
                                            ))
                                            DownloadForegroundService.update(getApplication(), task.id, task.fileName, downloadedHlsBytes(task), -1L)
                                        }
                                        break
                                    } finally {
                                        runCatching { stream.close() }
                                        unregisterDownloadBody(task.id, stream)
                                        if (!completed && resource.keyUrl != null) temporary.delete()
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    if (attempt == 2) throw error
                                    delay(300L * (attempt + 1))
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
            val needsSegmentMux = playlist.hasDiscontinuities || playlist.hasChangingInitializationMaps ||
                audioPlaylist?.let { it.hasDiscontinuities || it.hasChangingInitializationMaps } == true
            val hasInitializationMaps = videoPlans.any { it.initializationIndex != null } ||
                audioPlans.any { it.initializationIndex != null }
            if (hasInitializationMaps) require(task.fileName.endsWith(".mp4", true)) {
                "Fragmented MP4 HLS uses an initialization map; choose MP4 output."
            }
            val needsTrackMux = audioOnly || needsSegmentMux || audioPlans.isNotEmpty()
            if (needsTrackMux) {
                requireAvailableStorage(
                    base.parentFile?.absolutePath ?: getApplication<Application>().filesDir.absolutePath,
                    downloadedHlsBytes(task),
                )
            }
            val finalFile = when {
                needsTrackMux -> {
                    require(task.fileName.endsWith(".mp4", true)) {
                        "This HLS playlist needs timeline-aware audio/video joining; choose MP4 output."
                    }
                    val videoInputs = videoPlans.map { createHlsMuxInput(task, it, audio = false) }
                    val audioInputs = audioPlans.map { createHlsMuxInput(task, it, audio = true) }
                    val selectedPlans = videoPlans + audioPlans
                    val programDates = selectedPlans.mapNotNull { it.mediaResource.programDateTimeMs }
                    val commonProgramDateOriginMs = if (selectedPlans.isNotEmpty() && programDates.size == selectedPlans.size) {
                        programDates.minOrNull()
                    } else null
                    val videoTimeline = planHlsSegmentTimeline(
                        videoPlans.map { HlsSegmentTiming(it.mediaResource.durationUs, it.mediaResource.programDateTimeMs) },
                        commonProgramDateOriginMs,
                    )
                    val audioTimeline = planHlsSegmentTimeline(
                        audioPlans.map { HlsSegmentTiming(it.mediaResource.durationUs, it.mediaResource.programDateTimeMs) },
                        commonProgramDateOriginMs,
                    )
                    File("${base.absolutePath}.mp4").also {
                        requireAvailableStorage(
                            base.parentFile?.absolutePath ?: getApplication<Application>().filesDir.absolutePath,
                            downloadedHlsBytes(task),
                        )
                        MediaTrackMuxer.muxTrackPeriods(
                            videoFiles = videoInputs,
                            videoStartsUs = videoTimeline.startTimesUs,
                            audioFiles = audioInputs.takeIf { audioPlans.isNotEmpty() },
                            audioStartsUs = audioTimeline.startTimesUs.takeIf { audioPlans.isNotEmpty() },
                            output = it,
                            videoEndTimesUs = videoTimeline.endTimesUs,
                            audioEndTimesUs = audioTimeline.endTimesUs.takeIf { audioPlans.isNotEmpty() },
                        )
                    }
                }
                else -> {
                    val videoTrack = File("${base.absolutePath}.video")
                    assembleHlsTrack(videoPlans, videoTrack, task)
                    base.delete()
                    if (!videoTrack.renameTo(base)) throw java.io.IOException("Couldn't assemble HLS video")
                    base
                }
            }
            validateMediaOutput(
                finalFile,
                requireVideo = !audioOnly,
                requireAudio = audioOnly || task.audioConversionBitrateKbps > 0,
            )
            val context = getApplication<Application>()
            val targetUri = Uri.parse(task.uri)
            var publishFile = finalFile
            if (task.audioConversionBitrateKbps > 0) {
                convertedAudioFile.delete()
                trackedTask = trackedTask.copy(
                    sizeBytes = finalFile.length(),
                    totalBytes = finalFile.length(),
                    status = DownloadStatus.CONVERTING_AUDIO,
                    progressPercent = 80,
                )
                repository.upsertDownloadTask(trackedTask)
                DownloadForegroundService.update(context, task.id, "Converting audio · ${task.fileName}", 80L, 100L)
                MediaAudioTranscoder.transcode(
                    finalFile,
                    convertedAudioFile,
                    task.audioConversionBitrateKbps,
                ) { progress ->
                    val mappedProgress = task.audioStageProgressPercent(progress)
                    trackedTask = trackedTask.copy(progressPercent = mappedProgress)
                    repository.upsertDownloadTask(trackedTask)
                    DownloadForegroundService.update(
                        context,
                        task.id,
                        "Converting audio · ${task.fileName}",
                        mappedProgress.toLong(),
                        100L,
                    )
                }
                publishFile = convertedAudioFile
            }
            if (targetUri.scheme == "file") {
                val targetFile = File(targetUri.path ?: throw java.io.IOException("Invalid HLS destination"))
                requireAvailableStorage(targetFile.parentFile?.absolutePath ?: targetFile.absolutePath, publishFile.length())
            } else if (mediaStorePending || DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation)) {
                requireAvailableStorage(Environment.getExternalStorageDirectory().absolutePath, publishFile.length())
            }
            val target = if (targetUri.scheme == "file") {
                FileOutputStream(File(targetUri.path ?: throw java.io.IOException("Invalid HLS destination")))
            } else context.contentResolver.openOutputStream(targetUri, "w")
                ?: throw java.io.IOException("Couldn't open the HLS save location")
            val copiedBytes = copyFileToOutputCancellable(publishFile, target)
            require(copiedBytes == publishFile.length()) { "HLS output couldn't be fully written to the save location." }
            if (mediaStorePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.update(targetUri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
            val completed = trackedTask.copy(
                mimeType = when {
                    audioOnly || task.audioConversionBitrateKbps > 0 -> "audio/mp4"
                    task.fileName.endsWith(".mp4", true) -> "video/mp4"
                    else -> "video/mp2t"
                },
                sourceUrl = videoUrl, sizeBytes = publishFile.length(), totalBytes = publishFile.length(), status = DownloadStatus.COMPLETED,
                progressPercent = 100, errorMessage = "",
            )
            if (!task.privateMode) repository.recordDownload(completed)
            repository.removeDownloadTask(task.id)
            cleanupHlsParts(task)
            _downloadMessage.value = if (task.audioConversionBitrateKbps > 0) {
                "Saved ${task.fileName} as ${task.audioConversionBitrateKbps} kbps M4A audio."
            } else if (audioOnly) {
                "Saved ${task.fileName} as an audio-only HLS download."
            } else if (audioPlans.isNotEmpty()) {
                "Saved ${task.fileName} with the selected HLS audio track."
            } else "Saved ${task.fileName} from the HLS stream."
        } catch (cancelled: CancellationException) {
            persistCancelledDownload(trackedTask.copy(
                sizeBytes = downloadedHlsBytes(trackedTask), status = DownloadStatus.PAUSED,
                progressPercent = if (task.audioConversionBitrateKbps > 0) trackedTask.progressPercent else hlsProgress(trackedTask), errorMessage = "",
            ))
            throw cancelled
        } catch (error: Exception) {
            if (!currentCoroutineContext().isActive) {
                persistCancelledDownload(trackedTask.copy(
                    sizeBytes = downloadedHlsBytes(trackedTask), status = DownloadStatus.PAUSED,
                    progressPercent = if (task.audioConversionBitrateKbps > 0) trackedTask.progressPercent else hlsProgress(trackedTask), errorMessage = "",
                ))
                throw CancellationException("HLS download paused").apply { initCause(error) }
            }
            persistCancelledDownload(trackedTask.copy(
                sizeBytes = downloadedHlsBytes(trackedTask), status = DownloadStatus.FAILED,
                progressPercent = if (task.audioConversionBitrateKbps > 0) trackedTask.progressPercent else hlsProgress(trackedTask), errorMessage = error.message ?: "HLS download failed",
            ))
            throw error
        } finally {
            DownloadRuntime.bodies.remove(task.id)
            cleanupHlsMuxInputs(task)
            convertedAudioFile.delete()
        }
    }

private suspend fun BrowserViewModel.transferLiveHlsRecording(original: DownloadEntry, mediaStorePending: Boolean) {
        var task = original.copy(status = DownloadStatus.CONNECTING, totalBytes = -1L, progressPercent = 0, errorMessage = "")
        val plan = runCatching { org.json.JSONObject(task.sourceUrl) }.getOrNull()
            ?: throw IllegalArgumentException("Live recording plan is missing")
        val videoUrl = plan.optString("video").takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("Live HLS playlist URL is missing")
        val audioUrl = plan.optString("audio").takeIf(String::isNotBlank)
        val hasAudio = audioUrl != null
        val referer = plan.optString("page").ifBlank { videoUrl }
        val videoHlsKeyCache = mutableMapOf<String, ByteArray>()
        val audioHlsKeyCache = mutableMapOf<String, ByteArray>()
        var previousHlsSnapshot: HlsLivePlaylistSnapshot? = null
        var previousAudioHlsSnapshot: HlsLivePlaylistSnapshot? = null
        val outputBase = File(task.temporaryPath).apply { parentFile?.mkdirs() }
        HlsLiveSegmentStore.discardIncomplete(outputBase, hasAudio)
        var cursor = HlsLivePlaylistCursor(HlsLiveSegmentStore.lastHandledSequence(outputBase))
        var latestAdvertisedSequence: Long? = cursor.lastCapturedSequence
        var incompleteReason: String? = if (hasGapMarkers(task)) "The source playlist marked one or more media segments as unavailable." else null
        var terminalError: String? = null
        var targetDurationSeconds = 6.0
        var consecutiveFailures = 0
        var shouldFinalize = false
        var limitReached = false

        try {
            repository.upsertDownloadTask(task)
            DownloadForegroundService.update(
                getApplication(), task.id, "Connecting to live stream · ${task.fileName}", liveHlsBytes(task), -1L,
            )
            while (true) {
                currentCoroutineContext().ensureActive()
                if (DownloadRuntime.shouldStopGracefully(task.id)) {
                    shouldFinalize = true
                    break
                }
                if (System.currentTimeMillis() - task.downloadedAt >= BrowserViewModel.MAX_LIVE_HLS_DURATION_MS) {
                    limitReached = true
                    shouldFinalize = true
                    incompleteReason = "The 2-hour live recording limit was reached."
                    break
                }

                try {
                    task = task.copy(status = DownloadStatus.CONNECTING, errorMessage = "")
                    repository.upsertDownloadTask(task)
                    // A key URI may be reused while its bytes rotate; only cache within one manifest update.
                    videoHlsKeyCache.clear()
                    audioHlsKeyCache.clear()
                    val snapshot = fetchLiveHlsPlaylist(videoUrl, task, referer, previousHlsSnapshot)
                    previousHlsSnapshot = snapshot
                    snapshot.highestAdvertisedSequence?.let {
                        latestAdvertisedSequence = maxOf(latestAdvertisedSequence ?: it, it)
                    }
                    targetDurationSeconds = snapshot.targetDurationSeconds
                    val audioSnapshot = audioUrl?.let { url ->
                        fetchLiveHlsPlaylist(url, task, referer, previousAudioHlsSnapshot).also {
                            previousAudioHlsSnapshot = it
                        }
                    }
                    val audioPairs = if (audioSnapshot != null && audioSnapshot.segments.isNotEmpty() && snapshot.segments.isNotEmpty()) {
                        HlsLivePlaylistPairing.pair(snapshot, audioSnapshot).associate { it.first.sequence to it.second }
                    } else emptyMap()
                    val updateCursor = HlsLivePlaylistCursor(cursor.lastCapturedSequence)
                    val update = updateCursor.update(snapshot)
                    if (update.missedSequenceCount > 0L && incompleteReason == null) {
                        incompleteReason = "The live playlist window expired ${update.missedSequenceCount} segment(s) before they could be recorded."
                    }

                    if (update.newSegments.isEmpty()) {
                        task = task.copy(
                            status = if (snapshot.hasEndList) DownloadStatus.FINALIZING else DownloadStatus.WAITING_FOR_SEGMENTS,
                            sizeBytes = liveHlsBytes(task), totalBytes = -1L,
                            segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                        )
                        repository.upsertDownloadTask(task)
                        DownloadForegroundService.update(
                            getApplication(), task.id, "Waiting for live segments · ${task.fileName}", liveHlsBytes(task), -1L,
                        )
                    } else {
                        task = task.copy(status = DownloadStatus.RECORDING, totalBytes = -1L, errorMessage = "")
                        repository.upsertDownloadTask(task)
                        for (segment in update.newSegments) {
                            currentCoroutineContext().ensureActive()
                            if (DownloadRuntime.shouldStopGracefully(task.id)) {
                                shouldFinalize = true
                                break
                            }
                            if (segment.isGap) {
                                liveHlsGapMarker(task, segment.sequence).writeText("gap")
                                if (incompleteReason == null) incompleteReason = "The source playlist marked one or more media segments as unavailable."
                                cursor = HlsLivePlaylistCursor(segment.sequence)
                                continue
                            }
                            val pairedAudioSegment = if (hasAudio) audioPairs[segment.sequence] else null
                            if (hasAudio && pairedAudioSegment == null) continue
                            val segmentFile = liveHlsSegmentFile(task, segment.sequence)
                            val audioSegmentFile = pairedAudioSegment?.let { liveHlsSegmentFile(task, segment.sequence, audio = true) }
                            if (liveHlsPairMarker(task, segment.sequence).isFile && segmentFile.length() > 0L &&
                                (audioSegmentFile == null || audioSegmentFile.length() > 0L)) {
                                cursor = HlsLivePlaylistCursor(segment.sequence)
                                continue
                            }
                            ensureLiveHlsInitialization(
                                task, segment.initializationResource, audio = false, referer, videoHlsKeyCache,
                                segmentSequence = segment.sequence,
                            )
                            pairedAudioSegment?.let { paired ->
                                ensureLiveHlsInitialization(
                                    task, paired.initializationResource, audio = true, referer, audioHlsKeyCache,
                                    segmentSequence = segment.sequence,
                                )
                            }
                            segmentFile.delete()
                            audioSegmentFile?.delete()
                            val videoSaved = saveLiveMediaResource(
                                task,
                                MediaResource(segment.url, segment.rangeStart, segment.rangeLength, segment.keyUrl, segment.iv),
                                referer,
                                segmentFile,
                                videoHlsKeyCache,
                            )
                            val audioSaved = if (videoSaved && pairedAudioSegment != null && audioSegmentFile != null) {
                                saveLiveMediaResource(
                                    task,
                                    MediaResource(
                                        pairedAudioSegment.url,
                                        pairedAudioSegment.rangeStart,
                                        pairedAudioSegment.rangeLength,
                                        pairedAudioSegment.keyUrl,
                                        pairedAudioSegment.iv,
                                    ),
                                    // Separate audio renditions can also rotate AES-128 keys.
                                    referer,
                                    audioSegmentFile,
                                    audioHlsKeyCache,
                                )
                            } else videoSaved
                            if (!videoSaved || !audioSaved) {
                                segmentFile.delete()
                                audioSegmentFile?.delete()
                                limitReached = true
                                incompleteReason = "The recording reached its storage safety limit before a complete synchronized segment could be saved."
                                shouldFinalize = true
                                break
                            }
                            val metadata = org.json.JSONObject()
                                .put("kind", "hls")
                                .put("durationUs", hlsDurationUs(segment.durationSeconds))
                                .put("discontinuitySequence", segment.discontinuitySequence)
                                .put("videoInit", segment.initializationResource?.let { liveHlsInitializationIdentity(it, segment.sequence) })
                                .put("audioInit", pairedAudioSegment?.initializationResource?.let { liveHlsInitializationIdentity(it, segment.sequence) })
                            segment.programDateTimeMs?.let { metadata.put("programDateTimeMs", it) }
                            pairedAudioSegment?.programDateTimeMs?.let { metadata.put("audioProgramDateTimeMs", it) }
                            commitLiveHlsSegmentMetadata(task, segment.sequence, metadata)
                            cursor = HlsLivePlaylistCursor(segment.sequence)
                            val bytes = liveHlsBytes(task)
                            task = task.copy(
                                status = DownloadStatus.RECORDING,
                                sizeBytes = bytes,
                                totalBytes = -1L,
                                segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                                progressPercent = 0,
                                errorMessage = "",
                            )
                            repository.upsertDownloadTask(task)
                            DownloadForegroundService.update(
                                getApplication(), task.id, "Recording live · ${task.fileName}", bytes, -1L,
                            )
                        }
                    }
                    if (snapshot.hasEndList && (snapshot.highestAdvertisedSequence ?: -1L) >
                        (cursor.lastCapturedSequence ?: -1L) && incompleteReason == null) {
                        incompleteReason = "The live HLS playlist ended before every available synchronized segment could be recorded."
                    }
                    consecutiveFailures = 0
                    if (shouldFinalize || snapshot.hasEndList || limitReached) {
                        shouldFinalize = true
                        break
                    }
                    val intervalMs = (targetDurationSeconds * 500.0).toLong().coerceIn(1_000L, 20_000L)
                    waitForLivePlaylistOrStop(task.id, intervalMs)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: IllegalArgumentException) {
                    terminalError = error.message ?: "This live HLS stream uses an unsupported feature."
                    incompleteReason = terminalError
                    shouldFinalize = true
                    break
                } catch (error: Exception) {
                    consecutiveFailures++
                    cursor = HlsLivePlaylistCursor(HlsLiveSegmentStore.lastHandledSequence(outputBase))
                    if (consecutiveFailures >= BrowserViewModel.MAX_LIVE_HLS_RETRIES) {
                        terminalError = "The live stream could not reconnect after ${BrowserViewModel.MAX_LIVE_HLS_RETRIES} attempts: ${error.message ?: "network error"}"
                        incompleteReason = terminalError
                        shouldFinalize = true
                        break
                    }
                    task = task.copy(status = DownloadStatus.RECONNECTING, errorMessage = "Network interruption; reconnecting…")
                    repository.upsertDownloadTask(task)
                    DownloadForegroundService.update(
                        getApplication(), task.id, "Reconnecting live · ${task.fileName}", liveHlsBytes(task), -1L,
                    )
                    waitForLivePlaylistOrStop(task.id, (targetDurationSeconds * 500.0).toLong().coerceIn(2_000L, 20_000L))
                }
            }

            if (!shouldFinalize) throw java.io.IOException("Live recording stopped unexpectedly")
            incompleteReason = liveRecordingTailError(
                incompleteReason, latestAdvertisedSequence, cursor.lastCapturedSequence, "HLS",
            )
            val segments = liveHlsSegmentFiles(task, hasAudio).sortedBy { it.first }
            val segmentBytes = liveHlsBytes(task)
            if (segments.isEmpty()) {
                task = task.copy(
                    status = if (terminalError != null || limitReached) DownloadStatus.FAILED else DownloadStatus.CANCELLED,
                    sizeBytes = 0L,
                    totalBytes = -1L,
                    errorMessage = terminalError ?: if (limitReached) {
                        "A recording safety limit or the reserved free-storage threshold was reached before a complete segment could be saved."
                    } else "Recording stopped before a complete segment arrived.",
                )
                repository.upsertDownloadTask(task)
                if (task.status != DownloadStatus.FAILED) {
                    runCatching { getApplication<Application>().contentResolver.delete(Uri.parse(task.uri), null, null) }
                }
                return
            }
            for (index in 1 until segments.size) {
                if (segments[index].first != segments[index - 1].first + 1L && incompleteReason == null) {
                    incompleteReason = "The recording is missing one or more live media segments."
                }
            }

            task = task.copy(status = DownloadStatus.FINALIZING, sizeBytes = segmentBytes, totalBytes = -1L, errorMessage = "")
            repository.upsertDownloadTask(task)
            DownloadForegroundService.update(getApplication(), task.id, "Finalizing live · ${task.fileName}", segmentBytes, -1L)
            val needsMp4 = task.fileName.endsWith(".mp4", true)
            val finalFile = File("${task.temporaryPath}.live-final.${if (needsMp4) "mp4" else "ts"}")
            finalFile.delete()
            requireAvailableStorage(
                outputBase.parentFile?.absolutePath ?: getApplication<Application>().filesDir.absolutePath,
                segmentBytes,
            )
            if (needsMp4) {
                val videoPeriods = mutableListOf<File>()
                val audioPeriods = if (hasAudio) mutableListOf<File>() else null
                val videoStartsUs = mutableListOf<Long>()
                val audioStartsUs = if (hasAudio) mutableListOf<Long>() else null
                val metadataBySequence = segments.associate { (sequence, _) ->
                    sequence to readLiveHlsSegmentMetadata(task, sequence)
                }
                val programDates = segments.mapNotNull { (sequence, _) ->
                    metadataBySequence[sequence]?.optDouble("programDateTimeMs")
                        ?.takeIf { it.isFinite() && it > 0.0 }
                }
                val useProgramDateTimeline = programDates.size == segments.size && programDates.zipWithNext().all { (a, b) -> b >= a }
                val originDateMs = if (useProgramDateTimeline) {
                    segments.minOf { (sequence, _) ->
                        val metadata = metadataBySequence[sequence]!!
                        minOf(
                            metadata.optDouble("programDateTimeMs"),
                            metadata.optDouble("audioProgramDateTimeMs", metadata.optDouble("programDateTimeMs")),
                        )
                    }
                } else 0.0
                var timelineUs = 0L
                segments.forEach { (sequence, videoFile) ->
                    val metadata = metadataBySequence[sequence]
                    if (metadata == null && incompleteReason == null) {
                        incompleteReason = "Some saved live segments predate timeline metadata; their durations were estimated."
                    }
                    val durationUs = metadata?.optLong("durationUs", 0L)?.takeIf { it > 0L }
                        ?: hlsDurationUs(targetDurationSeconds)
                    val videoStartUs = if (useProgramDateTimeline && metadata != null) {
                        ((metadata.optDouble("programDateTimeMs") - originDateMs) * 1_000.0)
                            .takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE.toDouble() }?.toLong()
                            ?: throw java.io.IOException("Live HLS video timeline is invalid.")
                    } else timelineUs
                    videoStartsUs += videoStartUs
                    if (hasAudio) {
                        val audioStartUs = if (useProgramDateTimeline && metadata != null) {
                            ((metadata.optDouble("audioProgramDateTimeMs", metadata.optDouble("programDateTimeMs")) - originDateMs) * 1_000.0)
                                .takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE.toDouble() }?.toLong()
                                ?: throw java.io.IOException("Live HLS audio timeline is invalid.")
                        } else videoStartUs
                        audioStartsUs!! += audioStartUs
                    }
                    videoPeriods += createLiveHlsMuxPeriod(task, sequence, videoFile, metadata, audio = false)
                    if (hasAudio) {
                        val audioFile = liveHlsSegmentFile(task, sequence, audio = true)
                        audioPeriods!! += createLiveHlsMuxPeriod(task, sequence, audioFile, metadata, audio = true)
                    }
                    val timelineEndUs = try { Math.addExact(videoStartUs, durationUs) }
                    catch (_: ArithmeticException) { throw java.io.IOException("Live HLS recording timeline is too long.") }
                    timelineUs = maxOf(timelineUs, timelineEndUs)
                }
                MediaTrackMuxer.muxDashPeriods(videoPeriods, audioPeriods, videoStartsUs, audioStartsUs, finalFile)
            } else {
                val discontinuitySequences = segments.mapNotNull { (sequence, _) ->
                    readLiveHlsSegmentMetadata(task, sequence)?.optLong("discontinuitySequence")
                }.distinct()
                require(discontinuitySequences.size <= 1) {
                    "Discontinuous live HLS needs MP4 output to normalize segment timestamps."
                }
                require(!hasAudio && segments.none { (sequence, _) -> isFragmentedLiveSegment(task, sequence) }) {
                    "Live HLS audio or CMAF maps need MP4 output for safe muxing."
                }
                FileOutputStream(finalFile, false).use { output ->
                    segments.forEach { (_, file) -> file.inputStream().use { it.copyTo(output) } }
                    output.fd.sync()
                }
            }
            require(finalFile.isFile && finalFile.length() > 0L) {
                "Live recording output failed size validation."
            }
            validateMediaOutput(finalFile, requireVideo = true)
            val targetUri = Uri.parse(task.uri)
            if (targetUri.scheme == "file") {
                val targetPath = File(targetUri.path ?: throw java.io.IOException("Invalid live recording destination"))
                requireAvailableStorage(targetPath.parentFile?.absolutePath ?: targetPath.absolutePath, finalFile.length())
            } else if (mediaStorePending || DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation)) {
                requireAvailableStorage(Environment.getExternalStorageDirectory().absolutePath, finalFile.length())
            }
            val target = if (targetUri.scheme == "file") {
                FileOutputStream(File(targetUri.path ?: throw java.io.IOException("Invalid live recording destination")))
            } else getApplication<Application>().contentResolver.openOutputStream(targetUri, "w")
                ?: throw java.io.IOException("Couldn't open the live recording save location")
            val copiedBytes = finalFile.inputStream().use { input -> target.use { output -> input.copyTo(output) } }
            require(copiedBytes == finalFile.length()) { "Live recording couldn't be fully written to its destination." }
            if (mediaStorePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                getApplication<Application>().contentResolver.update(
                    targetUri,
                    ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                    null,
                    null,
                )
            }
            val outcome = liveRecordingOutcome(incompleteReason, limitReached, "HLS")
            val finalStatus = outcome.status
            val finalMime = if (needsMp4) "video/mp4" else "video/mp2t"
            val completed = task.copy(
                mimeType = finalMime,
                sourceUrl = videoUrl,
                sizeBytes = finalFile.length(),
                totalBytes = finalFile.length(),
                status = finalStatus,
                progressPercent = if (finalStatus == DownloadStatus.COMPLETED) 100 else 0,
                errorMessage = outcome.errorMessage,
            )
            if (!task.privateMode) repository.recordDownload(completed)
            repository.removeDownloadTask(task.id)
            cleanupHlsLiveParts(task)
            if (finalStatus == DownloadStatus.COMPLETED) {
                DownloadForegroundService.stop(
                    getApplication(), task.id, task.fileName, targetUri.toString(), finalMime,
                )
            }
            _downloadMessage.value = when {
                finalStatus == DownloadStatus.PARTIAL -> "Saved a partial live recording. ${outcome.errorMessage}"
                limitReached -> "Saved ${task.fileName}; the live-recording safety limit was reached."
                else -> "Saved live recording ${task.fileName}."
            }
        } catch (cancelled: CancellationException) {
            persistCancelledDownload(task.copy(
                sizeBytes = liveHlsBytes(task),
                totalBytes = -1L,
                segmentCount = liveHlsSegmentFiles(task).size,
                status = DownloadStatus.PAUSED,
                progressPercent = 0,
                errorMessage = "",
            ))
            throw cancelled
        } catch (error: Exception) {
            if (!currentCoroutineContext().isActive) {
                persistCancelledDownload(task.copy(
                    sizeBytes = liveHlsBytes(task),
                    totalBytes = -1L,
                    segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                    status = DownloadStatus.PAUSED,
                    errorMessage = "",
                ))
                throw CancellationException("Live HLS recording paused").apply { initCause(error) }
            }
            persistCancelledDownload(task.copy(
                sizeBytes = liveHlsBytes(task),
                totalBytes = -1L,
                segmentCount = liveHlsSegmentFiles(task).size,
                status = DownloadStatus.FAILED,
                progressPercent = 0,
                errorMessage = error.message ?: "Live HLS recording failed",
            ))
            throw error
        } finally {
            DownloadRuntime.bodies.remove(task.id)
            DownloadRuntime.clearGracefulStop(task.id)
        }
    }

private fun BrowserViewModel.hasGapMarkers(task: DownloadEntry): Boolean {
        val parent = File(task.temporaryPath).parentFile ?: return false
        val prefix = File(task.temporaryPath).name + ".live."
        return parent.listFiles().orEmpty().any { it.name.startsWith(prefix) && it.name.endsWith(".gap") }
    }

private fun BrowserViewModel.liveHlsDiskUsage(task: DownloadEntry): Long {
        val parent = File(task.temporaryPath).parentFile ?: return 0L
        val prefix = File(task.temporaryPath).name + ".live."
        return parent.listFiles().orEmpty().asSequence()
            .filter {
                it.name.startsWith(prefix) &&
                    (it.name.endsWith(".seg") || it.name.endsWith(".part") || (".mux." in it.name && it.name.endsWith(".mp4")))
            }
            .sumOf { it.length() }
    }

internal suspend fun BrowserViewModel.ensureLiveHlsInitialization(
        task: DownloadEntry,
        resource: MediaResource?,
        audio: Boolean,
        referer: String,
        hlsKeyCache: MutableMap<String, ByteArray> = mutableMapOf(),
        segmentSequence: Long? = null,
    ): File? {
        if (resource == null) return null
        val identity = liveHlsInitializationIdentity(resource, segmentSequence)
        val file = liveHlsInitializationFile(task, audio, identity)
        if (file.isFile && file.length() > 0L && resource.keyUrl == null) return file
        file.delete()
        require(saveLiveMediaResource(task, resource, referer, file, hlsKeyCache)) {
            "Recording storage safety limit was reached while saving the HLS initialization section."
        }
        return file
    }

    private class CountingMediaInputStream(input: java.io.InputStream) : java.io.FilterInputStream(input) {
        var bytesRead = 0L
            private set

        override fun read(): Int {
            val value = super.read()
            if (value >= 0) bytesRead++
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = super.read(buffer, offset, length)
            if (count > 0) bytesRead += count
            return count
        }
    }

internal suspend fun BrowserViewModel.saveLiveMediaResource(
        task: DownloadEntry,
        resource: MediaResource,
        referer: String,
        destination: File,
        hlsKeyCache: MutableMap<String, ByteArray>? = null,
    ): Boolean {
        val part = File("${destination.absolutePath}.part")
        destination.parentFile?.mkdirs()
        part.delete()
        val end = resource.rangeLength?.let { length ->
            try { Math.addExact(resource.rangeStart ?: 0L, length - 1L) }
            catch (_: ArithmeticException) { throw java.io.IOException("Live HLS byte range is too large.") }
        }
        val rangeHeader = if (resource.rangeLength != null) "bytes=${resource.rangeStart ?: 0L}-$end" else null
        val response = fetchGeckoResource(resource.url, task.privateMode, referer, rangeHeader, requestHeadersJson = task.requestHeadersJson)
        val stream = response.body ?: throw java.io.IOException("Live HLS media resource returned no body.")
        if (rangeHeader == null && response.statusCode != 200) {
            stream.close()
            throw java.io.IOException("Live HLS resource returned HTTP ${response.statusCode} without a requested range.")
        }
        if (rangeHeader != null) {
            val contentRange = response.headers.entries.firstOrNull { it.key.equals("content-range", true) }?.value
            try {
                DashSidxParser.validateRangeResponse(response.statusCode, contentRange, resource.rangeStart ?: 0L, resource.rangeLength!!)
            } catch (error: Exception) {
                stream.close()
                throw error
            }
        }
        registerDownloadBody(task.id, stream)
        var saved = false
        try {
            val encrypted = resource.keyUrl != null
            val countedEncryptedRange = if (encrypted && resource.rangeLength != null) CountingMediaInputStream(stream) else null
            val cipherInput = countedEncryptedRange ?: stream
            val key = resource.keyUrl?.let { url ->
                hlsKeyCache?.get(url) ?: fetchHlsKey(url, task.privateMode, referer, requestHeadersJson = task.requestHeadersJson).also { hlsKeyCache?.set(url, it) }
            }
            val content = if (key != null) {
                HlsAes128.decryptingStream(cipherInput, key, resource.iv ?: ByteArray(16))
            } else stream
            content.use { input ->
                FileOutputStream(part).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = resource.rangeLength.takeIf { !encrypted }
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (remaining == 0L) break
                        val requested = remaining?.let { minOf(buffer.size.toLong(), it).toInt() } ?: buffer.size
                        val count = input.read(buffer, 0, requested)
                        if (count < 0) break
                        val free = runCatching {
                            android.os.StatFs(File(task.temporaryPath).parentFile?.absolutePath
                                ?: getApplication<Application>().filesDir.absolutePath).availableBytes
                        }.getOrDefault(Long.MAX_VALUE)
                        if (liveHlsDiskUsage(task) + count > BrowserViewModel.MAX_LIVE_HLS_BYTES || free - count < BrowserViewModel.LIVE_HLS_STORAGE_RESERVE_BYTES) {
                            return false
                        }
                        output.write(buffer, 0, count)
                        if (remaining != null) remaining -= count
                    }
                    require(remaining == null || remaining == 0L) { "Live HLS byte range ended before the requested range was complete." }
                    if (!encrypted && resource.rangeLength != null) require(input.read() == -1) {
                        "Live HLS server returned more bytes than the requested byte range."
                    }
                    if (countedEncryptedRange != null) require(countedEncryptedRange.bytesRead == resource.rangeLength) {
                        "Encrypted live HLS byte range ended before the requested byte range was complete."
                    }
                    output.fd.sync()
                }
            }
            if (!part.renameTo(destination)) throw java.io.IOException("Couldn't commit a complete live HLS resource.")
            saved = true
            return true
        } finally {
            runCatching { stream.close() }
            unregisterDownloadBody(task.id, stream)
            if (!saved) part.delete()
        }
    }

internal suspend fun BrowserViewModel.assembleLiveHlsTrack(
        task: DownloadEntry,
        segments: List<Pair<Long, File>>,
        output: File,
        initialization: File?,
        audio: Boolean,
    ) {
        output.parentFile?.mkdirs()
        FileOutputStream(output, false).use { destination ->
            val buffer = ByteArray(64 * 1024)
            suspend fun append(file: File) {
                file.inputStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        destination.write(buffer, 0, count)
                    }
                }
            }
            initialization?.let { append(it) }
            segments.forEach { (sequence, videoFile) ->
                append(if (audio) liveHlsSegmentFile(task, sequence, audio = true) else videoFile)
            }
            destination.fd.sync()
        }
    }

internal suspend fun BrowserViewModel.waitForLivePlaylistOrStop(taskId: String, delayMs: Long) {
        var remaining = delayMs
        while (remaining > 0L && !DownloadRuntime.shouldStopGracefully(taskId)) {
            val slice = minOf(remaining, 500L)
            delay(slice)
            remaining -= slice
        }
    }

internal fun BrowserViewModel.hlsSegmentFile(task: DownloadEntry, index: Int) = File("${task.temporaryPath}.seg.$index")

internal fun BrowserViewModel.liveHlsSegmentFile(task: DownloadEntry, sequence: Long, audio: Boolean = false) =
        File("${task.temporaryPath}.live.$sequence.${if (audio) "audio" else "video"}.seg")

internal fun BrowserViewModel.liveHlsPairMarker(task: DownloadEntry, sequence: Long) =
        File("${task.temporaryPath}.live.$sequence.complete")

internal fun BrowserViewModel.commitLiveHlsSegmentMetadata(task: DownloadEntry, sequence: Long, metadata: org.json.JSONObject) {
        val marker = liveHlsPairMarker(task, sequence)
        val part = File("${marker.absolutePath}.part")
        part.parentFile?.mkdirs()
        FileOutputStream(part, false).use { output ->
            output.write(metadata.toString().toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        if (marker.exists() && !marker.delete()) {
            part.delete()
            throw java.io.IOException("Couldn't replace a live recording commit marker.")
        }
        if (!part.renameTo(marker)) {
            part.delete()
            throw java.io.IOException("Couldn't commit live segment metadata.")
        }
    }

internal fun BrowserViewModel.readLiveHlsSegmentMetadata(task: DownloadEntry, sequence: Long): org.json.JSONObject? =
        runCatching {
            org.json.JSONObject(liveHlsPairMarker(task, sequence).readText())
                .takeIf { it.optString("kind") in setOf("hls", "dash") }
        }.getOrNull()

private fun BrowserViewModel.isFragmentedLiveSegment(task: DownloadEntry, sequence: Long): Boolean {
        val metadata = readLiveHlsSegmentMetadata(task, sequence)
        if (metadata != null) return !metadata.isNull("videoInit") && metadata.optString("videoInit").isNotBlank()
        return liveHlsInitializationFile(task).let { it.isFile && it.length() > 0L }
    }

internal fun BrowserViewModel.createLiveHlsMuxPeriod(
        task: DownloadEntry,
        sequence: Long,
        mediaFile: File,
        metadata: org.json.JSONObject?,
        audio: Boolean,
    ): File {
        require(mediaFile.isFile && mediaFile.length() > 0L) { "A committed HLS segment is missing during finalization." }
        val key = if (audio) "audioInit" else "videoInit"
        val identity = metadata?.takeIf { it.has(key) && !it.isNull(key) }
            ?.optString(key)?.takeIf(String::isNotBlank)
        val initialization = identity?.let { liveHlsInitializationFile(task, audio, it) }
            ?: if (metadata == null) liveHlsInitializationFile(task, audio).takeIf { it.isFile && it.length() > 0L } else null
        if (identity != null) require(initialization?.let { it.isFile && it.length() > 0L } == true) {
            "A live HLS initialization map required by a saved segment is missing."
        }
        val output = File("${task.temporaryPath}.live.$sequence.mux.${if (audio) "audio" else "video"}.mp4")
        output.parentFile?.mkdirs()
        output.delete()
        val bytesNeeded = mediaFile.length() + (initialization?.length() ?: 0L)
        val directory = output.parentFile?.absolutePath ?: getApplication<Application>().filesDir.absolutePath
        val free = runCatching { android.os.StatFs(directory).availableBytes }.getOrDefault(Long.MAX_VALUE)
        require(liveHlsDiskUsage(task) + bytesNeeded <= BrowserViewModel.MAX_LIVE_HLS_BYTES &&
            free - bytesNeeded >= BrowserViewModel.LIVE_HLS_STORAGE_RESERVE_BYTES) {
            "Not enough safe temporary storage to join live HLS segments."
        }
        FileOutputStream(output, false).use { destination ->
            initialization?.inputStream()?.use { it.copyTo(destination) }
            mediaFile.inputStream().use { it.copyTo(destination) }
            destination.fd.sync()
        }
        return output
    }

private fun BrowserViewModel.liveHlsGapMarker(task: DownloadEntry, sequence: Long) =
        File("${task.temporaryPath}.live.$sequence.gap")

internal fun BrowserViewModel.liveHlsInitializationFile(task: DownloadEntry, audio: Boolean = false, identity: String? = null) =
        File("${task.temporaryPath}.live.${if (audio) "audio" else "video"}.init${identity?.let { ".${it.take(24)}" } ?: ""}.seg")

internal fun BrowserViewModel.liveHlsInitializationIdentity(resource: MediaResource, segmentSequence: Long? = null): String {
        val identity = buildString {
            append(resource.url).append('|').append(resource.rangeStart ?: -1L).append('|')
            append(resource.rangeLength ?: -1L).append('|').append(resource.keyUrl.orEmpty()).append('|')
            append(resource.iv?.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }.orEmpty())
            if (resource.keyUrl != null && segmentSequence != null) append("|segment=").append(segmentSequence)
        }
        return java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }

internal fun BrowserViewModel.liveHlsSegmentFiles(task: DownloadEntry, requireAudioPair: Boolean = hasLiveHlsAudio(task)): List<Pair<Long, File>> {
        return HlsLiveSegmentStore.committed(File(task.temporaryPath), requireAudioPair)
    }

internal fun BrowserViewModel.liveHlsBytes(task: DownloadEntry): Long {
        val pairedAudio = hasLiveHlsAudio(task)
        val segmentBytes = liveHlsSegmentFiles(task, pairedAudio).sumOf { (_, video) ->
            video.length() + if (pairedAudio) liveHlsSegmentFile(task, liveHlsSequence(video), audio = true).length() else 0L
        }
        val prefix = File(task.temporaryPath).name + ".live."
        val initializationBytes = File(task.temporaryPath).parentFile?.listFiles().orEmpty().asSequence()
            .filter { it.name.startsWith(prefix) && ".init." in it.name && it.name.endsWith(".seg") }
            .sumOf(File::length)
        return segmentBytes + initializationBytes
    }

private fun BrowserViewModel.liveHlsSequence(video: File): Long =
        video.name.substringAfterLast(".live.").substringBefore('.').toLongOrNull() ?: -1L

private fun BrowserViewModel.hlsDurationUs(durationSeconds: Double): Long {
        require(durationSeconds.isFinite() && durationSeconds > 0.0) { "HLS segment duration is invalid." }
        val durationUs = durationSeconds * 1_000_000.0
        require(durationUs < Long.MAX_VALUE.toDouble()) { "HLS segment duration is too large." }
        return durationUs.toLong().coerceAtLeast(1L)
    }

private fun BrowserViewModel.hasLiveHlsAudio(task: DownloadEntry): Boolean =
        runCatching { org.json.JSONObject(task.sourceUrl).optString("audio").isNotBlank() }.getOrDefault(false)

internal fun BrowserViewModel.cleanupHlsLiveParts(task: DownloadEntry) {
        val parent = File(task.temporaryPath).parentFile ?: return
        val prefix = File(task.temporaryPath).name + ".live."
        parent.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.delete() }
        File("${task.temporaryPath}.live-final.ts").delete()
        File("${task.temporaryPath}.live-final.mp4").delete()
        File("${task.temporaryPath}.live-video-track").delete()
        File("${task.temporaryPath}.live-audio-track").delete()
    }

private fun BrowserViewModel.createHlsMuxInput(task: DownloadEntry, plan: HlsSegmentFilePlan, audio: Boolean): File {
        val mediaFile = hlsSegmentFile(task, plan.mediaIndex)
        require(mediaFile.isFile && mediaFile.length() > 0L) { "An HLS media segment is missing during muxing." }
        val initialization = plan.initializationIndex?.let { hlsSegmentFile(task, it) }
        if (initialization == null) return mediaFile
        require(initialization.isFile && initialization.length() > 0L) {
            "An HLS initialization section is missing during muxing."
        }
        val output = File("${task.temporaryPath}.hls-mux.${if (audio) "audio" else "video"}.${plan.mediaIndex}.mp4")
        val bytesNeeded = try { Math.addExact(initialization.length(), mediaFile.length()) }
        catch (_: ArithmeticException) { throw java.io.IOException("HLS mux input is too large.") }
        requireAvailableStorage(
            output.parentFile?.absolutePath ?: getApplication<Application>().filesDir.absolutePath,
            bytesNeeded,
        )
        FileOutputStream(output, false).use { destination ->
            initialization.inputStream().use { it.copyTo(destination) }
            mediaFile.inputStream().use { it.copyTo(destination) }
            destination.fd.sync()
        }
        return output
    }

private fun BrowserViewModel.assembleHlsTrack(plans: List<HlsSegmentFilePlan>, output: File, task: DownloadEntry) {
        val first = plans.firstOrNull() ?: throw IllegalArgumentException("HLS track contains no media segments.")
        val initialization = first.initializationIndex?.let { hlsSegmentFile(task, it) }
        val bytesNeeded = plans.sumOf { hlsSegmentFile(task, it.mediaIndex).length() } + (initialization?.length() ?: 0L)
        requireAvailableStorage(
            output.parentFile?.absolutePath ?: getApplication<Application>().filesDir.absolutePath,
            bytesNeeded,
        )
        FileOutputStream(output, false).use { destination ->
            initialization?.inputStream()?.use { it.copyTo(destination) }
            plans.forEach { plan -> hlsSegmentFile(task, plan.mediaIndex).inputStream().use { it.copyTo(destination) } }
            destination.fd.sync()
        }
    }

private suspend fun BrowserViewModel.fetchHlsKey(
    url: String,
    privateMode: Boolean,
    referer: String,
    requestHeadersJson: String = "",
): ByteArray {
    val response = fetchGeckoResource(url, privateMode, referer, requestHeadersJson = requestHeadersJson)
        if (response.statusCode !in 200..299) {
            response.body?.close()
            throw java.io.IOException("HLS AES key returned HTTP ${response.statusCode}")
        }
        val bytes = response.body?.use { input ->
            val buffer = ByteArray(17)
            var offset = 0
            while (offset < buffer.size) {
                val count = input.read(buffer, offset, buffer.size - offset)
                if (count < 0) break
                offset += count
            }
            buffer.copyOf(offset)
        } ?: throw java.io.IOException("HLS AES key response has no body")
        require(bytes.size == 16) { "HLS AES-128 key must contain 16 bytes" }
        return bytes
    }

internal fun BrowserViewModel.skipFully(input: java.io.InputStream, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) remaining -= skipped
            else if (input.read() < 0) throw java.io.EOFException("HLS range starts beyond end of resource")
            else remaining--
        }
    }

private fun BrowserViewModel.downloadedHlsBytes(task: DownloadEntry): Long =
        (0 until task.segmentCount.coerceAtLeast(0)).sumOf { index ->
            hlsSegmentFile(task, index).length() + File("${hlsSegmentFile(task, index).absolutePath}.part").length()
        }

private fun BrowserViewModel.hlsProgress(task: DownloadEntry): Int {
        val count = task.segmentCount
        if (count <= 0) return 0
        val done = (0 until count).count { hlsSegmentFile(task, it).exists() }
        return (done * 100 / count).coerceAtMost(99)
    }

internal fun BrowserViewModel.cleanupHlsParts(task: DownloadEntry) {
        repeat(task.segmentCount.coerceAtLeast(0)) { index ->
            val segment = hlsSegmentFile(task, index)
            segment.delete()
            File("${segment.absolutePath}.part").delete()
        }
        listOf("", ".video", ".audio", ".mp4", ".manifest.sha256", ".manifest.sha256.part")
            .forEach { File(task.temporaryPath + it).delete() }
        cleanupHlsMuxInputs(task)
        cleanupHlsLiveParts(task)
    }

private fun BrowserViewModel.cleanupHlsMuxInputs(task: DownloadEntry) {
        val parent = File(task.temporaryPath).parentFile ?: return
        val prefix = File(task.temporaryPath).name + ".hls-mux."
        parent.listFiles().orEmpty().filter { it.name.startsWith(prefix) }.forEach { it.delete() }
    }
