package com.aroet.espium.download

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.Build
import android.provider.MediaStore
import com.aroet.espium.browser.BrowserManifestParser
import com.aroet.espium.browser.BrowserMediaCoordinator
import com.aroet.espium.browser.BrowserViewModel
import com.aroet.espium.browser.DashLiveResourcePairing
import com.aroet.espium.browser.DashLiveSegmentCursor
import com.aroet.espium.browser.DashManifestInfo
import com.aroet.espium.browser.DashRepresentation
import com.aroet.espium.browser.DashRepresentationSelection
import com.aroet.espium.browser.DashSidxIndex
import com.aroet.espium.browser.DashSidxParser
import com.aroet.espium.browser.DashSidxResolver
import com.aroet.espium.browser.DownloadForegroundService
import com.aroet.espium.browser.DownloadRuntime
import com.aroet.espium.browser.MediaResource
import com.aroet.espium.browser.MediaAudioTranscoder
import com.aroet.espium.browser.MediaTrackMuxer
import com.aroet.espium.browser.HlsLiveSegmentStore
import com.aroet.espium.browser.selectDashRepresentations
import com.aroet.espium.browser.selectDashRepresentationForPeriod
import com.aroet.espium.browser.liveRecordingOutcome
import com.aroet.espium.browser.liveRecordingTailError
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

internal suspend fun BrowserViewModel.transferLiveDashRecordingEngine(original: DownloadEntry, mediaStorePending: Boolean) {
        var task = original.copy(status = DownloadStatus.CONNECTING, totalBytes = -1L, progressPercent = 0, errorMessage = "")
        val plan = runCatching { org.json.JSONObject(task.sourceUrl) }.getOrNull()
            ?: throw IllegalArgumentException("Live DASH recording plan is missing")
        val mpdUrl = plan.optString("mpd").takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("Live DASH MPD URL is missing")
        val referer = plan.optString("page").ifBlank { mpdUrl }
        val videoId = plan.optString("video").takeIf(String::isNotBlank)
            ?: throw IllegalArgumentException("Selected live DASH video representation is missing")
        val audioId = plan.optString("audio").takeIf(String::isNotBlank)
        val hasAudio = audioId != null
        val outputBase = File(task.temporaryPath).apply { parentFile?.mkdirs() }
        var refreshMpdUrl = mpdUrl
        HlsLiveSegmentStore.discardIncomplete(outputBase, hasAudio)
        var cursor = DashLiveSegmentCursor(HlsLiveSegmentStore.lastHandledSequence(outputBase))
        var latestAdvertisedSequence: Long? = cursor.lastSequence
        var incompleteReason: String? = null
        var terminalError: String? = null
        var updateIntervalMs = 5_000L
        var dashClockOffsetUs: Long? = null
        var failures = 0
        var shouldFinalize = false
        var limitReached = false

        try {
            repository.upsertDownloadTask(task)
            while (true) {
                currentCoroutineContext().ensureActive()
                if (DownloadRuntime.shouldStopGracefully(task.id)) {
                    shouldFinalize = true
                    break
                }
                if (System.currentTimeMillis() - task.downloadedAt >= BrowserViewModel.MAX_LIVE_HLS_DURATION_MS) {
                    shouldFinalize = true
                    limitReached = true
                    incompleteReason = "The 2-hour live recording limit was reached."
                    break
                }
                try {
                    task = task.copy(status = DownloadStatus.CONNECTING, errorMessage = "")
                    repository.upsertDownloadTask(task)
                    val response = fetchGeckoResource(refreshMpdUrl, task.privateMode, referer, requestHeadersJson = task.requestHeadersJson)
                    val body = response.body ?: throw java.io.IOException("Live DASH MPD response has no data")
                    if (response.statusCode !in 200..299) {
                        body.close()
                        throw java.io.IOException("Live DASH MPD returned HTTP ${response.statusCode}")
                    }
                    val text = readBoundedMediaManifest(body)
                    val manifest = BrowserManifestParser.parseDashManifestModel(text, refreshMpdUrl)
                    if (manifest.dynamic && dashClockOffsetUs == null) {
                        dashClockOffsetUs = resolveDashClockOffsetUs(manifest, refreshMpdUrl, task.privateMode, referer, requestHeadersJson = task.requestHeadersJson)
                    }
                    val parsed = BrowserManifestParser.parseDashManifest(manifest, BrowserManifestParser.currentDashTimeUs(dashClockOffsetUs ?: 0L), BrowserViewModel.MAX_DASH_PERIODS, BrowserViewModel.MAX_DASH_SEGMENTS)
                    manifest.locations.firstOrNull()?.url?.toString()?.let { nextManifestUrl ->
                        require(BrowserMediaCoordinator.isSafeHttpUrl(nextManifestUrl)) { "Dynamic DASH MPD Location must use HTTP or HTTPS." }
                        refreshMpdUrl = nextManifestUrl
                    }
                    updateIntervalMs = parsed.minUpdatePeriodMs.coerceIn(1_000L, 30_000L)
                    if (parsed.isDynamic && parsed.periods.size > 1 &&
                        liveHlsSegmentFiles(task, hasAudio).any { (sequence, _) ->
                            readLiveHlsSegmentMetadata(task, sequence)?.optString("kind") != "dash"
                        }) {
                        throw IllegalArgumentException(
                            "This multi-period live DASH recording has legacy segments from an older app version. Start a new recording to keep its Period timeline intact.",
                        )
                    }
                    val selectedVideoReference = parsed.periods.asSequence()
                        .flatMap { it.video.asSequence() }
                        .firstOrNull { it.id == videoId }
                        ?: BrowserManifestParser.dashReferenceFromPlan(plan, "videoReference", videoId, isVideo = true)
                        ?: throw IllegalArgumentException("Selected live DASH video quality has no compatible representation in the current MPD window.")
                    val selectedAudioReference = audioId?.let { id ->
                        parsed.periods.asSequence()
                            .flatMap { it.audio.asSequence() }
                            .firstOrNull { it.id == id }
                            ?: BrowserManifestParser.dashReferenceFromPlan(plan, "audioReference", id, isVideo = false)
                            ?: throw IllegalArgumentException("Selected live DASH audio quality has no compatible representation in the current MPD window.")
                    }
                    val selections = parsed.periods.map { period ->
                        DashRepresentationSelection(
                            video = selectDashRepresentationForPeriod(period.video, videoId, selectedVideoReference),
                            audio = selectedAudioReference?.let { selected ->
                                selectDashRepresentationForPeriod(period.audio, audioId, selected)
                            },
                        )
                    }
                    val videoSegments = selections.flatMap { selection ->
                        resolveDashResources(selection.video, task, referer).filter { it.sequenceNumber != null }
                    }.sortedBy { it.sequenceNumber }
                    val audioSegments = selections.flatMap { selection ->
                        selection.audio?.let { audioRepresentation ->
                            resolveDashResources(audioRepresentation, task, referer).filter { it.sequenceNumber != null }
                        }.orEmpty()
                    }.sortedBy { it.sequenceNumber }
                    require(videoSegments.size.toLong() + audioSegments.size.toLong() <= BrowserViewModel.MAX_DASH_SEGMENTS.toLong()) {
                        "Live DASH window contains too many selected segments to record safely."
                    }
                    videoSegments.lastOrNull()?.sequenceNumber?.let {
                        latestAdvertisedSequence = maxOf(latestAdvertisedSequence ?: it, it)
                    }
                    val pairedSegments = if (selectedAudioReference != null && videoSegments.isNotEmpty() && audioSegments.isNotEmpty()) {
                        val pairs = DashLiveResourcePairing.pair(videoSegments, audioSegments)
                        require(pairs.isNotEmpty()) {
                            "Live DASH audio and video indexes don't currently expose aligned segments."
                        }
                        pairs.associate { (videoResource, audioResource) -> videoResource.sequenceNumber!! to audioResource }
                    } else emptyMap()
                    val update = DashLiveSegmentCursor(cursor.lastSequence).update(videoSegments)
                    if (update.missedSequenceCount > 0L && incompleteReason == null) {
                        incompleteReason = "The DASH time-shift window expired ${update.missedSequenceCount} segment(s) before they could be recorded."
                    }
                    if (update.newResources.isEmpty()) {
                        task = task.copy(
                            status = if (parsed.isDynamic) DownloadStatus.WAITING_FOR_SEGMENTS else DownloadStatus.FINALIZING,
                            sizeBytes = liveHlsBytes(task), totalBytes = -1L,
                            segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                        )
                        repository.upsertDownloadTask(task)
                    } else {
                        task = task.copy(status = DownloadStatus.RECORDING, totalBytes = -1L, errorMessage = "")
                        repository.upsertDownloadTask(task)
                        for (videoResource in update.newResources) {
                            currentCoroutineContext().ensureActive()
                            if (DownloadRuntime.shouldStopGracefully(task.id)) {
                                shouldFinalize = true
                                break
                            }
                            val sequence = videoResource.sequenceNumber ?: continue
                            val audioResource = if (selectedAudioReference != null) pairedSegments[sequence] else null
                            if (selectedAudioReference != null && audioResource == null) continue
                            val videoFile = liveHlsSegmentFile(task, sequence)
                            val audioFile = audioResource?.let { liveHlsSegmentFile(task, sequence, audio = true) }
                            if (liveHlsPairMarker(task, sequence).isFile && videoFile.length() > 0L &&
                                (audioFile == null || audioFile.length() > 0L)) {
                                if (readLiveHlsSegmentMetadata(task, sequence) == null) {
                                    ensureLiveHlsInitialization(task, videoResource.initializationResource, audio = false, referer)
                                    audioResource?.initializationResource?.let { initialization ->
                                        ensureLiveHlsInitialization(task, initialization, audio = true, referer)
                                    }
                                    val recoveredMetadata = org.json.JSONObject()
                                        .put("kind", "dash")
                                        .put("durationUs", videoResource.durationUs ?: 0L)
                                        .put("presentationTimeUs", videoResource.presentationTimeUs ?: 0L)
                                        .put("videoInit", videoResource.initializationResource?.let(::liveHlsInitializationIdentity))
                                        .put("audioInit", audioResource?.initializationResource?.let(::liveHlsInitializationIdentity))
                                    audioResource?.presentationTimeUs?.let { recoveredMetadata.put("audioPresentationTimeUs", it) }
                                    commitLiveHlsSegmentMetadata(
                                        task,
                                        sequence,
                                        recoveredMetadata,
                                    )
                                }
                                cursor = DashLiveSegmentCursor(sequence)
                                continue
                            }
                            ensureLiveHlsInitialization(
                                task, videoResource.initializationResource, audio = false, referer,
                            )
                            audioResource?.initializationResource?.let { initialization ->
                                ensureLiveHlsInitialization(task, initialization, audio = true, referer)
                            }
                            videoFile.delete()
                            audioFile?.delete()
                            val savedVideo = saveLiveMediaResource(task, videoResource, referer, videoFile)
                            val savedAudio = if (savedVideo && audioResource != null && audioFile != null) {
                                saveLiveMediaResource(task, audioResource, referer, audioFile)
                            } else savedVideo
                            if (!savedVideo || !savedAudio) {
                                videoFile.delete()
                                audioFile?.delete()
                                limitReached = true
                                incompleteReason = "The recording reached its storage safety limit before a complete DASH segment pair was saved."
                                shouldFinalize = true
                                break
                            }
                            val committedMetadata = org.json.JSONObject()
                                .put("kind", "dash")
                                .put("durationUs", videoResource.durationUs ?: 0L)
                                .put("presentationTimeUs", videoResource.presentationTimeUs ?: 0L)
                                .put("videoInit", videoResource.initializationResource?.let(::liveHlsInitializationIdentity))
                                .put("audioInit", audioResource?.initializationResource?.let(::liveHlsInitializationIdentity))
                            audioResource?.presentationTimeUs?.let { committedMetadata.put("audioPresentationTimeUs", it) }
                            commitLiveHlsSegmentMetadata(task, sequence, committedMetadata)
                            cursor = DashLiveSegmentCursor(sequence)
                            task = task.copy(
                                status = DownloadStatus.RECORDING,
                                sizeBytes = liveHlsBytes(task),
                                totalBytes = -1L,
                                segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                                progressPercent = 0,
                                errorMessage = "",
                            )
                            repository.upsertDownloadTask(task)
                            DownloadForegroundService.update(
                                getApplication(), task.id, "Recording live · ${task.fileName}", liveHlsBytes(task), -1L,
                            )
                        }
                    }
                    failures = 0
                    if (shouldFinalize || !parsed.isDynamic || limitReached) {
                        shouldFinalize = true
                        break
                    }
                    waitForLivePlaylistOrStop(task.id, updateIntervalMs)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: IllegalArgumentException) {
                    terminalError = error.message ?: "This live DASH presentation uses an unsupported feature."
                    incompleteReason = terminalError
                    shouldFinalize = true
                    break
                } catch (error: Exception) {
                    failures++
                    cursor = DashLiveSegmentCursor(HlsLiveSegmentStore.lastHandledSequence(outputBase))
                    if (failures >= BrowserViewModel.MAX_LIVE_HLS_RETRIES) {
                        terminalError = "The live DASH stream could not reconnect after ${BrowserViewModel.MAX_LIVE_HLS_RETRIES} attempts: ${error.message ?: "network error"}"
                        incompleteReason = terminalError
                        shouldFinalize = true
                        break
                    }
                    task = task.copy(status = DownloadStatus.RECONNECTING, errorMessage = "Network interruption; reconnecting…")
                    repository.upsertDownloadTask(task)
                    DownloadForegroundService.update(
                        getApplication(), task.id, "Reconnecting live · ${task.fileName}", liveHlsBytes(task), -1L,
                    )
                    waitForLivePlaylistOrStop(task.id, updateIntervalMs.coerceAtLeast(2_000L))
                }
            }

            if (!shouldFinalize) throw java.io.IOException("Live DASH recording stopped unexpectedly")
            incompleteReason = liveRecordingTailError(
                incompleteReason, latestAdvertisedSequence, cursor.lastSequence, "DASH",
            )
            val segments = liveHlsSegmentFiles(task, hasAudio).sortedBy { it.first }
            if (segments.isEmpty()) {
                task = task.copy(
                    status = if (terminalError != null || limitReached) DownloadStatus.FAILED else DownloadStatus.CANCELLED,
                    sizeBytes = 0L, totalBytes = -1L,
                    errorMessage = terminalError ?: incompleteReason ?: "Recording stopped before a complete DASH segment arrived.",
                )
                repository.upsertDownloadTask(task)
                if (task.status != DownloadStatus.FAILED) {
                    runCatching { getApplication<Application>().contentResolver.delete(Uri.parse(task.uri), null, null) }
                }
                return
            }
            for (index in 1 until segments.size) {
                val previous = readLiveHlsSegmentMetadata(task, segments[index - 1].first)
                val current = readLiveHlsSegmentMetadata(task, segments[index].first)
                val previousEnd = previous?.let {
                    runCatching { Math.addExact(it.optLong("presentationTimeUs"), it.optLong("durationUs")) }.getOrNull()
                }
                val currentStart = current?.takeIf { it.has("presentationTimeUs") }?.optLong("presentationTimeUs")
                val hasTimelineGap = previousEnd != null && currentStart != null && currentStart > previousEnd &&
                    runCatching { Math.subtractExact(currentStart, previousEnd) }.getOrDefault(Long.MAX_VALUE) > 1_000_000L
                val legacyGap = previous == null || current == null
                if ((hasTimelineGap || (legacyGap && segments[index].first != segments[index - 1].first + 1L)) && incompleteReason == null) {
                    incompleteReason = "The recording is missing one or more live DASH segments."
                }
            }
            val totalBytes = liveHlsBytes(task)
            task = task.copy(status = DownloadStatus.FINALIZING, sizeBytes = totalBytes, totalBytes = -1L, errorMessage = "")
            repository.upsertDownloadTask(task)
            DownloadForegroundService.update(getApplication(), task.id, "Finalizing live · ${task.fileName}", totalBytes, -1L)
            requireAvailableStorage(
                outputBase.parentFile?.absolutePath ?: getApplication<Application>().filesDir.absolutePath,
                totalBytes,
            )
            val finalFile = File("${task.temporaryPath}.live-final.mp4")
            val hasTimelineMetadata = segments.all { (sequence, _) ->
                val metadata = readLiveHlsSegmentMetadata(task, sequence)
                metadata?.optString("kind") == "dash" && metadata.has("presentationTimeUs") && metadata.has("durationUs")
            }
            if (hasTimelineMetadata) {
                if (hasAudio && segments.any { (sequence, _) ->
                        readLiveHlsSegmentMetadata(task, sequence)?.has("audioPresentationTimeUs") != true
                    } && incompleteReason == null) {
                    incompleteReason = "Some resumed live DASH audio segments lack separate timing metadata; their audio offset was aligned to video."
                }
                val timelineOriginUs = segments.minOf { (sequence, _) ->
                    val metadata = requireNotNull(readLiveHlsSegmentMetadata(task, sequence))
                    minOf(
                        metadata.optLong("presentationTimeUs"),
                        if (hasAudio) metadata.optLong("audioPresentationTimeUs", metadata.optLong("presentationTimeUs"))
                        else metadata.optLong("presentationTimeUs"),
                    )
                }
                val videoPeriods = mutableListOf<File>()
                val audioPeriods = if (hasAudio) mutableListOf<File>() else null
                val videoStartsUs = mutableListOf<Long>()
                val audioStartsUs = if (hasAudio) mutableListOf<Long>() else null
                segments.forEach { (sequence, videoFile) ->
                    val metadata = readLiveHlsSegmentMetadata(task, sequence)
                    val presentationTimeUs = requireNotNull(metadata).optLong("presentationTimeUs")
                    videoStartsUs += Math.subtractExact(presentationTimeUs, timelineOriginUs)
                    videoPeriods += createLiveHlsMuxPeriod(task, sequence, videoFile, metadata, audio = false)
                    if (hasAudio) {
                        audioStartsUs!! += Math.subtractExact(
                            metadata.optLong("audioPresentationTimeUs", presentationTimeUs),
                            timelineOriginUs,
                        )
                        val audioFile = liveHlsSegmentFile(task, sequence, audio = true)
                        audioPeriods!! += createLiveHlsMuxPeriod(task, sequence, audioFile, metadata, audio = true)
                    }
                }
                MediaTrackMuxer.muxDashPeriods(videoPeriods, audioPeriods, videoStartsUs, audioStartsUs, finalFile)
            } else {
                // Resume recordings created by older app versions using their original track join.
                val videoTrack = File("${task.temporaryPath}.live-video-track")
                assembleLiveHlsTrack(
                    task, segments, videoTrack,
                    liveHlsInitializationFile(task).takeIf { it.isFile && it.length() > 0L }, audio = false,
                )
                val audioTrack = if (hasAudio) File("${task.temporaryPath}.live-audio-track").also {
                    assembleLiveHlsTrack(
                        task, segments, it,
                        liveHlsInitializationFile(task, audio = true).takeIf { file -> file.isFile && file.length() > 0L },
                        audio = true,
                    )
                } else null
                MediaTrackMuxer.muxDashTracks(videoTrack, audioTrack, finalFile)
            }
            validateMediaOutput(finalFile, requireVideo = true)
            val targetUri = Uri.parse(task.uri)
            if (targetUri.scheme == "file") {
                val targetPath = File(targetUri.path ?: throw java.io.IOException("Invalid live DASH destination"))
                requireAvailableStorage(targetPath.parentFile?.absolutePath ?: targetPath.absolutePath, finalFile.length())
            } else if (mediaStorePending || DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation)) {
                requireAvailableStorage(Environment.getExternalStorageDirectory().absolutePath, finalFile.length())
            }
            val target = if (targetUri.scheme == "file") {
                FileOutputStream(File(targetUri.path ?: throw java.io.IOException("Invalid live DASH destination")))
            } else getApplication<Application>().contentResolver.openOutputStream(targetUri, "w")
                ?: throw java.io.IOException("Couldn't open the live DASH save location")
            val copied = finalFile.inputStream().use { input -> target.use { output -> input.copyTo(output) } }
            require(copied == finalFile.length()) { "Live DASH recording couldn't be fully written to its destination." }
            if (mediaStorePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                getApplication<Application>().contentResolver.update(
                    targetUri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null,
                )
            }
            val outcome = liveRecordingOutcome(incompleteReason, limitReached, "DASH")
            val status = outcome.status
            val completed = task.copy(
                mimeType = "video/mp4", sourceUrl = mpdUrl, sizeBytes = finalFile.length(), totalBytes = finalFile.length(),
                status = status, progressPercent = if (status == DownloadStatus.COMPLETED) 100 else 0,
                errorMessage = outcome.errorMessage,
            )
            if (!task.privateMode) repository.recordDownload(completed)
            repository.removeDownloadTask(task.id)
            cleanupHlsLiveParts(task)
            cleanupDashParts(task)
            DownloadForegroundService.stop(getApplication(), task.id, task.fileName, targetUri.toString(), "video/mp4")
            _downloadMessage.value = if (status == DownloadStatus.PARTIAL) {
                "Saved a partial live DASH recording. ${outcome.errorMessage}"
            } else "Saved live DASH recording ${task.fileName}."
        } catch (cancelled: CancellationException) {
            persistCancelledDownload(task.copy(
                sizeBytes = liveHlsBytes(task), totalBytes = -1L,
                segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                status = DownloadStatus.PAUSED, progressPercent = 0, errorMessage = "",
            ))
            throw cancelled
        } catch (error: Exception) {
            if (!currentCoroutineContext().isActive) {
                persistCancelledDownload(task.copy(
                    sizeBytes = liveHlsBytes(task), totalBytes = -1L,
                    segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                    status = DownloadStatus.PAUSED, errorMessage = "",
                ))
                throw CancellationException("Live DASH recording paused").apply { initCause(error) }
            }
            persistCancelledDownload(task.copy(
                sizeBytes = liveHlsBytes(task), totalBytes = -1L,
                segmentCount = liveHlsSegmentFiles(task, hasAudio).size,
                status = DownloadStatus.FAILED, progressPercent = 0,
                errorMessage = error.message ?: "Live DASH recording failed",
            ))
            throw error
        } finally {
            DownloadRuntime.bodies.remove(task.id)
            DownloadRuntime.clearGracefulStop(task.id)
        }
    }

internal suspend fun BrowserViewModel.transferDashDownloadEngine(original: DownloadEntry, mediaStorePending: Boolean) {
        val mode = runCatching { org.json.JSONObject(original.sourceUrl).optString("mode") }.getOrDefault("")
        if (mode == "live") {
            require(original.audioConversionBitrateKbps == 0) {
                "Audio-only conversion isn't available for live DASH streams."
            }
            transferLiveDashRecording(original, mediaStorePending)
            return
        }
        var task = original.copy(status = DownloadStatus.DOWNLOADING, progressPercent = 0, errorMessage = "")
        val temp = File(task.temporaryPath)
        val convertedAudioFile = File("${temp.absolutePath}.audio.m4a")
        temp.parentFile?.mkdirs()
        val base = File(task.temporaryPath)
        base.parentFile?.mkdirs()
        checkAvailableDiskSpace(base, task.totalBytes.takeIf { it > 0L } ?: (50L * 1024L * 1024L))
        try {
            repository.upsertDownloadTask(task)
            val plan = org.json.JSONObject(task.sourceUrl)
            val mpdUrl = plan.getString("mpd")
            val referer = plan.optString("page").ifBlank { mpdUrl }
            val audioOnly = plan.optBoolean("audioOnly", false)
            val videoId = plan.optString("video").takeIf(String::isNotBlank)
            val audioId = plan.optString("audio").takeIf(String::isNotBlank)
            require(audioOnly || videoId != null) { "Selected DASH video representation is missing." }
            require(!audioOnly || audioId != null) { "Selected DASH audio representation is missing." }
            val manifestResponse = fetchGeckoResource(mpdUrl, task.privateMode, referer, requestHeadersJson = task.requestHeadersJson)
            val manifestBody = manifestResponse.body ?: throw java.io.IOException("MPD response has no data")
            val manifestText = readBoundedMediaManifest(manifestBody)
            if (manifestResponse.statusCode !in 200..299) throw java.io.IOException("MPD returned HTTP ${manifestResponse.statusCode}")
            val parsed = BrowserManifestParser.parseDashManifest(manifestText, mpdUrl, BrowserViewModel.MAX_DASH_PERIODS, BrowserViewModel.MAX_DASH_SEGMENTS)
            require(!parsed.isDynamic) { "A live DASH MPD needs the Start recording action." }
            val selectedVideoReference = videoId?.let { id -> parsed.video.singleOrNull { it.id == id }
                ?: throw IllegalArgumentException("Selected DASH video representation is no longer available.") }
            val selectedAudioReference = audioId?.let { id ->
                parsed.audio.singleOrNull { it.id == id }
                    ?: throw IllegalArgumentException("Selected DASH audio representation is no longer available.")
            }
            val selections = if (audioOnly) emptyList() else parsed.periods.map { period ->
                DashRepresentationSelection(
                    video = selectDashRepresentationForPeriod(period.video, requireNotNull(videoId), requireNotNull(selectedVideoReference)),
                    audio = selectedAudioReference?.let { selected ->
                        selectDashRepresentationForPeriod(period.audio, requireNotNull(audioId), selected)
                    },
                )
            }
            val videoSpans = mutableListOf<Pair<Int, Int>>()
            val audioSpans = mutableListOf<Pair<Int, Int>>()
            val muxVideoPeriodStarts = mutableListOf<Long>()
            val muxAudioPeriodStarts = mutableListOf<Long>()
            val resources = mutableListOf<MediaResource>()
            var hasAudioTrack = audioOnly
            if (audioOnly) {
                parsed.periods.forEach { period ->
                    val selectedAudio = selectDashRepresentationForPeriod(
                        period.audio, requireNotNull(audioId), requireNotNull(selectedAudioReference),
                    )
                    val audioTimelineStartUs = selectedAudio.resources
                        .filter { it.sequenceNumber != null }
                        .mapNotNull { it.presentationTimeUs }
                        .minOrNull() ?: 0L
                    muxAudioPeriodStarts += try { Math.addExact(period.startUs, audioTimelineStartUs) }
                        catch (_: ArithmeticException) { throw IllegalArgumentException("DASH audio Period timeline is too large.") }
                    val periodResources = resolveDashResources(selectedAudio, task, referer)
                    audioSpans += resources.size to periodResources.size
                    resources += periodResources
                }
            } else {
                selections.forEachIndexed { periodIndex, selection ->
                    val videoTimelineStartUs = selection.video.resources
                        .filter { it.sequenceNumber != null }
                        .mapNotNull { it.presentationTimeUs }
                        .minOrNull() ?: 0L
                    muxVideoPeriodStarts += try { Math.addExact(parsed.periods[periodIndex].startUs, videoTimelineStartUs) }
                        catch (_: ArithmeticException) { throw IllegalArgumentException("DASH Period timeline is too large.") }
                    val audioTimelineStartUs = selection.audio?.resources
                        ?.filter { it.sequenceNumber != null }
                        ?.mapNotNull { it.presentationTimeUs }
                        ?.minOrNull() ?: 0L
                    muxAudioPeriodStarts += try { Math.addExact(parsed.periods[periodIndex].startUs, audioTimelineStartUs) }
                        catch (_: ArithmeticException) { throw IllegalArgumentException("DASH audio Period timeline is too large.") }
                    val periodResources = resolveDashResources(selection.video, task, referer)
                    videoSpans += resources.size to periodResources.size
                    resources += periodResources
                }
                hasAudioTrack = selections.firstOrNull()?.audio != null
                if (hasAudioTrack) selections.forEach { selection ->
                    val selectedAudio = selection.audio
                        ?: throw IllegalArgumentException("The selected DASH audio representation is missing from a later Period.")
                    val periodResources = resolveDashResources(selectedAudio, task, referer)
                    audioSpans += resources.size to periodResources.size
                    resources += periodResources
                }
            }
            require(resources.size <= BrowserViewModel.MAX_DASH_SEGMENTS) { "DASH download has too many segments" }
            val fingerprintParts = listOf(manifestText) + resources.map {
                "${it.url}|${it.rangeStart ?: -1L}|${it.rangeLength ?: -1L}"
            }
            val manifestReset = reconcileChunkManifest(task, "dash", fingerprintManifests(fingerprintParts))
            task = task.copy(
                totalBytes = -1L,
                segmentCount = resources.size,
                sizeBytes = if (manifestReset) 0L else downloadedDashBytes(task),
                progressPercent = task.networkStageProgressPercent(
                    if (manifestReset) 0 else dashProgress(task).coerceAtMost(99),
                ),
            )
            repository.upsertDownloadTask(task)
            val progressMutex = Mutex()
            val completedCount = java.util.concurrent.atomic.AtomicInteger(
                resources.indices.count { dashSegmentFile(task, it).exists() },
            )
            coroutineScope {
                resources.indices.chunked(hlsMaxParallelSegments).forEach { batch ->
                    batch.map { index ->
                        async(kotlinx.coroutines.Dispatchers.IO) {
                            val segment = dashSegmentFile(task, index)
                            if (segment.exists()) return@async
                            downloadRangedResource(resources[index], task, referer, segment)
                            val done = completedCount.incrementAndGet()
                            progressMutex.withLock {
                                repository.upsertDownloadTask(task.copy(
                                    sizeBytes = downloadedDashBytes(task),
                                    progressPercent = task.networkStageProgressPercent((done * 100 / resources.size).coerceAtMost(99)),
                                    status = DownloadStatus.DOWNLOADING,
                                ))
                                DownloadForegroundService.update(getApplication(), task.id, task.fileName, downloadedDashBytes(task), -1L)
                            }
                        }
                    }.awaitAll()
                }
            }
            val videoTrackFiles = videoSpans.mapIndexed { index, (start, count) ->
                File("${temp.absolutePath}.video.p$index").also { file -> assembleDashTrack(count, start, file, task) }
            }
            val audioTrackFiles = if (hasAudioTrack) audioSpans.mapIndexed { index, (start, count) ->
                File("${temp.absolutePath}.audio.p$index").also { file -> assembleDashTrack(count, start, file, task) }
            } else null
            val outputFile = File("${temp.absolutePath}.mp4")
            MediaTrackMuxer.muxDashPeriods(
                videoTrackFiles,
                audioTrackFiles,
                muxVideoPeriodStarts,
                muxAudioPeriodStarts.takeIf { hasAudioTrack },
                outputFile,
            )
            validateMediaOutput(
                outputFile,
                requireVideo = !audioOnly,
                requireAudio = audioOnly || task.audioConversionBitrateKbps > 0,
            )

            val context = getApplication<Application>()
            val targetUri = Uri.parse(task.uri)
            var publishFile = outputFile
            if (task.audioConversionBitrateKbps > 0) {
                convertedAudioFile.delete()
                task = task.copy(
                    sizeBytes = outputFile.length(),
                    totalBytes = outputFile.length(),
                    status = DownloadStatus.CONVERTING_AUDIO,
                    progressPercent = 80,
                )
                repository.upsertDownloadTask(task)
                DownloadForegroundService.update(context, task.id, "Converting audio · ${task.fileName}", 80L, 100L)
                MediaAudioTranscoder.transcode(
                    outputFile,
                    convertedAudioFile,
                    task.audioConversionBitrateKbps,
                ) { progress ->
                    val mappedProgress = task.audioStageProgressPercent(progress)
                    task = task.copy(progressPercent = mappedProgress)
                    repository.upsertDownloadTask(task)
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
                val targetFile = File(targetUri.path ?: throw java.io.IOException("Invalid DASH destination"))
                requireAvailableStorage(targetFile.parentFile?.absolutePath ?: targetFile.absolutePath, publishFile.length())
            } else if (mediaStorePending || DownloadFileManager.isEspiumDownloadsLocation(task.storageLocation)) {
                requireAvailableStorage(Environment.getExternalStorageDirectory().absolutePath, publishFile.length())
            }
            val target = if (targetUri.scheme == "file") {
                FileOutputStream(File(targetUri.path ?: throw java.io.IOException("Invalid DASH destination")))
            } else context.contentResolver.openOutputStream(targetUri, "w")
                ?: throw java.io.IOException("Couldn't open the DASH save location")
            val copiedBytes = copyFileToOutputCancellable(publishFile, target)
            require(copiedBytes == publishFile.length()) { "DASH output couldn't be fully written to the save location." }
            if (mediaStorePending && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.update(targetUri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
            val completed = task.copy(
                mimeType = if (audioOnly || task.audioConversionBitrateKbps > 0) "audio/mp4" else "video/mp4",
                sourceUrl = mpdUrl, sizeBytes = publishFile.length(), totalBytes = publishFile.length(),
                status = DownloadStatus.COMPLETED, progressPercent = 100, errorMessage = "",
            )
            if (!task.privateMode) repository.recordDownload(completed)
            repository.removeDownloadTask(task.id)
            cleanupDashParts(task)
            _downloadMessage.value = if (task.audioConversionBitrateKbps > 0) {
                "Saved ${task.fileName} as ${task.audioConversionBitrateKbps} kbps M4A audio."
            } else if (audioOnly) {
                "Saved ${task.fileName} as an audio-only DASH download."
            } else "Saved ${task.fileName} with the selected DASH video and audio quality."
        } catch (cancelled: CancellationException) {
            persistCancelledDownload(task.copy(
                sizeBytes = downloadedDashBytes(task), status = DownloadStatus.PAUSED,
                progressPercent = if (task.audioConversionBitrateKbps > 0) task.progressPercent else dashProgress(task), errorMessage = "",
            ))
            throw cancelled
        } catch (error: Exception) {
            if (!currentCoroutineContext().isActive) {
                persistCancelledDownload(task.copy(
                    sizeBytes = downloadedDashBytes(task), status = DownloadStatus.PAUSED,
                    progressPercent = if (task.audioConversionBitrateKbps > 0) task.progressPercent else dashProgress(task), errorMessage = "",
                ))
                throw CancellationException("DASH download paused").apply { initCause(error) }
            }
            persistCancelledDownload(task.copy(
                sizeBytes = downloadedDashBytes(task), status = DownloadStatus.FAILED,
                progressPercent = if (task.audioConversionBitrateKbps > 0) task.progressPercent else dashProgress(task), errorMessage = error.message ?: "DASH download failed",
            ))
            throw error
        } finally {
            convertedAudioFile.delete()
        }
    }

private suspend fun BrowserViewModel.resolveDashResources(
        representation: DashRepresentation,
        task: DownloadEntry,
        referer: String,
    ): List<MediaResource> {
        val indexResource = representation.indexResource ?: return representation.resources
        val start = indexResource.rangeStart
            ?: throw java.io.IOException("DASH SIDX index has no byte-range start")
        val length = indexResource.rangeLength
            ?: throw java.io.IOException("DASH SIDX index has no byte-range length")
        val rootIndex = fetchDashSidxIndex(indexResource.url, start, length, task, referer)
        val segments = if (representation.isDynamic) {
            val presentationOffsetUs = try {
                Math.subtractExact(representation.periodStartUs, representation.presentationTimeOffsetUs)
            } catch (_: ArithmeticException) {
                throw java.io.IOException("DASH SIDX presentation offset is too large.")
            }
            DashSidxResolver.resolveTimed(rootIndex, presentationOffsetUs) { reference ->
                fetchDashSidxIndex(indexResource.url, reference.byteStart, reference.byteLength, task, referer)
            }.map { timed ->
                val endUs = try { Math.addExact(timed.presentationTimeUs, timed.durationUs) }
                catch (_: ArithmeticException) { throw java.io.IOException("DASH SIDX timeline is too long.") }
                MediaResource(
                    url = representation.baseUrl,
                    rangeStart = timed.reference.byteStart,
                    rangeLength = timed.reference.byteLength,
                    sequenceNumber = endUs,
                    presentationTimeUs = timed.presentationTimeUs,
                    durationUs = timed.durationUs,
                    initializationResource = representation.resources.firstOrNull { it.sequenceNumber == null },
                )
            }
        } else {
            val leafReferences = DashSidxResolver.resolve(rootIndex) { reference ->
                fetchDashSidxIndex(indexResource.url, reference.byteStart, reference.byteLength, task, referer)
            }
            leafReferences.map { reference ->
                MediaResource(
                    url = representation.baseUrl,
                    rangeStart = reference.byteStart,
                    rangeLength = reference.byteLength,
                )
            }
        }
        val resolved = representation.resources + segments
        require(resolved.isNotEmpty() && resolved.size <= BrowserViewModel.MAX_DASH_SEGMENTS) {
            "DASH SIDX contains too many media segments"
        }
        return resolved
    }

private suspend fun BrowserViewModel.fetchDashSidxIndex(
        url: String,
        start: Long,
        length: Long,
        task: DownloadEntry,
        referer: String,
    ): DashSidxIndex {
        require(length in 1L..(2L * 1024L * 1024L)) { "DASH SIDX index range is too large to inspect safely" }
        val end = try { Math.addExact(start, length - 1L) } catch (_: ArithmeticException) {
            throw java.io.IOException("DASH SIDX range is too large")
        }
        val response = fetchGeckoResource(url, task.privateMode, referer, "bytes=$start-$end", requestHeadersJson = task.requestHeadersJson)
        val body = response.body ?: throw java.io.IOException("DASH SIDX response has no data")
        val bytes = try {
            DashSidxParser.validateRangeResponse(
                response.statusCode,
                response.headers.entries.firstOrNull { it.key.equals("content-range", true) }?.value,
                start,
                length,
            )
            body.use { input ->
                val result = ByteArrayOutputStream(length.toInt())
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    require(total + read <= length.toInt()) { "DASH server returned more SIDX data than requested" }
                    result.write(buffer, 0, read)
                    total += read
                }
                require(total.toLong() == length) { "DASH server returned an incomplete SIDX range" }
                result.toByteArray()
            }
        } finally {
            runCatching { body.close() }
        }
        return DashSidxParser.parse(bytes, start)
    }

// Retry transient failures like HLS does; the .part file lets each attempt resume.
private suspend fun BrowserViewModel.downloadRangedResource(resource: MediaResource, task: DownloadEntry, referer: String, destination: File) {
    for (attempt in 0..2) {
        try {
            downloadRangedResourceOnce(resource, task, referer, destination)
            return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (attempt == 2) throw error
            kotlinx.coroutines.delay(300L * (attempt + 1))
        }
    }
}

private suspend fun BrowserViewModel.downloadRangedResourceOnce(resource: MediaResource, task: DownloadEntry, referer: String, destination: File) {
        val temporary = File("${destination.absolutePath}.part")
        temporary.parentFile?.mkdirs()
        val rangeState = prepareResourceRange(resource, temporary)
        if (resource.rangeLength != null && rangeState.existingBytes == resource.rangeLength) {
            if (!temporary.renameTo(destination)) throw java.io.IOException("Couldn't finish DASH segment")
            return
        }
        val response = fetchGeckoResource(resource.url, task.privateMode, referer, rangeState.requestHeader, requestHeadersJson = task.requestHeadersJson)
        val body = response.body ?: throw java.io.IOException("DASH segment response has no data")
        if (response.statusCode !in 200..299) {
            body.close()
            throw java.io.IOException("DASH segment returned HTTP ${response.statusCode}")
        }
        if (rangeState.requestHeader != null && response.statusCode !in setOf(200, 206)) {
            body.close()
            throw java.io.IOException("Server didn't honor the DASH byte range")
        }
        if (response.statusCode == 206) {
            try {
                verifyPartialContentRange(response, rangeState, resource.rangeLength)
            } catch (error: Exception) {
                body.close()
                throw error
            }
        }
        registerDownloadBody(task.id, body)
        try {
            body.use { input ->
                if (rangeState.requestHeader != null && response.statusCode == 200) skipFully(input, rangeState.absoluteStart)
                java.io.FileOutputStream(temporary, rangeState.append).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = rangeState.remainingBytes
                    while (remaining != 0L) {
                        currentCoroutineContext().ensureActive()
                        val requested = remaining?.let { minOf(buffer.size.toLong(), it).toInt() } ?: buffer.size
                        val read = input.read(buffer, 0, requested)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        if (remaining != null) remaining -= read
                    }
                    require(remaining == null || remaining == 0L) { "DASH byte range ended early" }
                }
            }
            if (!temporary.renameTo(destination)) throw java.io.IOException("Couldn't store DASH segment")
        } finally {
            runCatching { body.close() }
            unregisterDownloadBody(task.id, body)
        }
    }

private fun BrowserViewModel.assembleDashTrack(segmentCount: Int, startIndex: Int, output: File, task: DownloadEntry) {
        output.outputStream().use { out ->
            repeat(segmentCount) { offset -> dashSegmentFile(task, startIndex + offset).inputStream().use { it.copyTo(out) } }
        }
    }

internal fun BrowserViewModel.dashSegmentFile(task: DownloadEntry, index: Int) = File("${task.temporaryPath}.seg.$index")

private fun BrowserViewModel.downloadedDashBytes(task: DownloadEntry): Long =
        (0 until task.segmentCount.coerceAtLeast(0)).sumOf { index ->
            dashSegmentFile(task, index).length() + File("${dashSegmentFile(task, index).absolutePath}.part").length()
        }

private fun BrowserViewModel.dashProgress(task: DownloadEntry): Int {
        val count = task.segmentCount
        if (count <= 0) return 0
        return ((0 until count).count { dashSegmentFile(task, it).exists() } * 100 / count).coerceAtMost(99)
    }

internal fun BrowserViewModel.cleanupDashParts(task: DownloadEntry) {
        repeat(task.segmentCount.coerceAtLeast(0)) {
            val segment = dashSegmentFile(task, it)
            segment.delete()
            File("${segment.absolutePath}.part").delete()
        }
        listOf("", ".part", ".video", ".audio", ".mp4", ".manifest.sha256", ".manifest.sha256.part")
            .forEach { File(task.temporaryPath + it).delete() }
        val parent = File(task.temporaryPath).parentFile ?: return
        val prefix = File(task.temporaryPath).name
        parent.listFiles().orEmpty().filter {
            it.name.startsWith("$prefix.video.p") || it.name.startsWith("$prefix.audio.p")
        }.forEach { it.delete() }
    }
