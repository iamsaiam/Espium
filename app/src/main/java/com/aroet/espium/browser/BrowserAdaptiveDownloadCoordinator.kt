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

private fun fallbackBitrateForHeight(height: Int): Long {
    return when {
        height >= 2160 -> 12_000_000L
        height >= 1440 -> 6_000_000L
        height >= 1080 -> 3_500_000L
        height >= 720 -> 1_800_000L
        height >= 480 -> 800_000L
        height >= 360 -> 450_000L
        else -> 1_800_000L
    }
}

private fun estimateAdaptiveSizeBytes(bandwidthBitsPerSecond: Long, height: Int = 0, durationSeconds: Double? = null): Long? {
    val duration = durationSeconds?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val effectiveBw = if (bandwidthBitsPerSecond > 0L) bandwidthBitsPerSecond else fallbackBitrateForHeight(height)
    val bytes = effectiveBw.toDouble() * duration / 8.0
    return bytes.takeIf { it.isFinite() && it >= 1.0 && it < Long.MAX_VALUE.toDouble() }?.toLong()
}

private data class HlsLeafSizeEstimate(
    val sizeBytes: Long?,
    val bandwidth: Long?,
    val durationSeconds: Double,
)

private suspend fun BrowserViewModel.estimateHlsLeafSize(
    text: String,
    baseUrl: String,
    privateMode: Boolean,
    referer: String,
    requestHeadersJson: String = "",
): HlsLeafSizeEstimate? {
    val playlist = runCatching { HlsPlaylistParser.parse(text, baseUrl) }.getOrNull() ?: return null
    if (!playlist.hasEndList) return null
    val durationSeconds = playlist.segments.sumOf { (it.durationUs ?: 0L).toDouble() / 1_000_000.0 }
        .takeIf { it.isFinite() && it > 0.0 } ?: return null
    val initializationResources = playlist.segments.mapNotNull { it.initializationResource }
        .distinctBy { listOf(it.url, it.rangeStart, it.rangeLength) }
    val allRangesKnown = playlist.segments.all { it.rangeLength != null } &&
        initializationResources.all { it.rangeLength != null }
    if (allRangesKnown) {
        val bytes = (playlist.segments.sumOf { it.rangeLength!!.toDouble() } +
            initializationResources.sumOf { it.rangeLength!!.toDouble() })
        val bitrate = bytes * 8.0 / durationSeconds
        if (bytes.isFinite() && bitrate.isFinite() && bytes >= 1.0 && bitrate >= 1.0 && bytes < Long.MAX_VALUE.toDouble() && bitrate < Long.MAX_VALUE.toDouble()) {
            return HlsLeafSizeEstimate(bytes.toLong(), bitrate.toLong(), durationSeconds)
        }
    }

    val sampleIndices = listOf(0, playlist.segments.size / 2, playlist.segments.lastIndex).distinct()
    val sampleSegments = sampleIndices.map(playlist.segments::get)
    val measurements = kotlinx.coroutines.coroutineScope {
        sampleSegments.map { segment ->
            async(Dispatchers.IO) {
                val bytes = segment.rangeLength?.takeIf { it > 0L } ?: runCatching {
                    var response = fetchGeckoResource(segment.url, privateMode, referer, "bytes=0-0", requestHeadersJson = requestHeadersJson)
                    if (response.statusCode !in 200..299) {
                        response.body?.let { runCatching { it.close() } }
                        response = fetchGeckoResource(segment.url, privateMode, referer, "bytes=0-2047", requestHeadersJson = requestHeadersJson)
                    }
                    try {
                        if (response.statusCode !in 200..299) return@runCatching null
                        val headers = response.headers.entries
                        val contentRange = headers.firstOrNull { it.key.equals("content-range", true) }?.value.orEmpty()
                        contentRange.substringAfter('/', "").toLongOrNull()?.takeIf { it > 0L }
                            ?: if (response.statusCode == 200) {
                                headers.firstOrNull { it.key.equals("content-length", true) }?.value?.toLongOrNull()?.takeIf { it > 0L }
                            } else null
                    } finally {
                        response.body?.let { runCatching { it.close() } }
                    }
                }.getOrNull()
                val segmentDuration = (segment.durationUs ?: 0L).toDouble() / 1_000_000.0
                bytes?.takeIf { it > 0L }?.takeIf { segmentDuration > 0.0 }?.let { it.toDouble() to segmentDuration }
            }
        }.awaitAll().filterNotNull()
    }
    val sampledDuration = measurements.sumOf { it.second }
    val sampledBytes = measurements.sumOf { it.first }
    if (sampledDuration <= 0.0 || sampledBytes <= 0.0) {
        val fallbackBw = fallbackBitrateForHeight(720)
        val estimatedBytes = fallbackBw.toDouble() * durationSeconds / 8.0
        return HlsLeafSizeEstimate(estimatedBytes.toLong(), fallbackBw, durationSeconds)
    }
    val bitrate = sampledBytes * 8.0 / sampledDuration
    val estimatedBytes = bitrate * durationSeconds / 8.0
    if (!bitrate.isFinite() || !estimatedBytes.isFinite() || bitrate < 1.0 || estimatedBytes < 1.0 || estimatedBytes >= Long.MAX_VALUE.toDouble()) {
        val fallbackBw = fallbackBitrateForHeight(720)
        val estimatedBytes = fallbackBw.toDouble() * durationSeconds / 8.0
        return HlsLeafSizeEstimate(estimatedBytes.toLong(), fallbackBw, durationSeconds)
    }
    return HlsLeafSizeEstimate(estimatedBytes.toLong(), bitrate.toLong(), durationSeconds)
}

/** Direct/HLS/DASH preparation, quality selection, muxing, and save orchestration. */
internal fun BrowserViewModel.coordinateDownloadDetectedMedia(media: DetectedMedia, privateMode: Boolean) {
    if (media.format == "HLS") {
        prepareHlsDownload(media, privateMode)
        return
    }
    if (media.format == "DASH") {
        prepareDashDownload(media, privateMode)
        return
    }
    if (media.format !in BrowserViewModel.DIRECT_MEDIA_FORMATS) {
        _downloadMessage.value = "Espium can't download this media format. Try the website's own download option."
        return
    }
    val session = activeTab?.session ?: return
    val pageUrl = activeTab?.url.orEmpty()
    val referer = media.requestReferer
        .takeIf(BrowserMediaCoordinator::isSafeHttpReferer)
        ?: pageUrl.takeIf(BrowserMediaCoordinator::isSafeHttpReferer).orEmpty()
    val flags = if (privateMode) GeckoWebExecutor.FETCH_FLAGS_PRIVATE else GeckoWebExecutor.FETCH_FLAGS_NONE
    val requestBuilder = org.mozilla.geckoview.WebRequest.Builder(media.url)
        .header("Accept-Encoding", "identity")
    if (referer.isNotBlank()) {
        requestBuilder.referrer(referer)
        val origin = browserRequestOrigin(referer)
        if (origin != null && origin != browserRequestOrigin(media.url)) {
            requestBuilder.header("Origin", origin)
        }
    }
    val request = requestBuilder.build()
    GeckoWebExecutor(runtime).fetch(request, flags).accept(
        { response ->
            if (response == null) {
                _downloadMessage.value = "Could not open this media source."
            } else receiveDownload(session, response, media.format)
        },
        { error -> _downloadMessage.value = "Could not open this media source: ${error?.message ?: "request failed"}" },
    )
}

internal fun BrowserViewModel.coordinateCancelMediaPreparation() {
    mediaPreparationRevision++
    mediaPreparationJob?.cancel()
    _mediaPreparation.value = null
}

internal fun BrowserViewModel.coordinatePrepareHlsDownload(
    media: DetectedMedia,
    privateMode: Boolean,
    websiteCornerFlow: Boolean = false,
    requestRefererOverride: String? = null,
    fallbackMediaCandidates: List<DetectedMedia> = emptyList(),
    fallbackDashCandidate: DetectedMedia? = null,
) {
    cancelMediaPreparation()
    val request = mediaPreparationRevision
    val pageUrl = activeTab?.url.orEmpty().ifBlank { media.url }
    val fallbackReferer = requestRefererOverride?.takeIf(BrowserMediaCoordinator::isSafeHttpReferer) ?: pageUrl
    _mediaPreparation.value = "Loading video qualities…"
    mediaPreparationJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        try {
            var selectedMedia: DetectedMedia? = null
            var selectedText: String? = null
            var selectedReferer = fallbackReferer
            var selectedVariants: List<HlsVariant> = emptyList()
            var selectedAudioVariants: List<HlsAudioVariant> = emptyList()
            var selectedScore = -1
            var lastPlaylistError: Exception? = null
            val detectedHls = activeTab?.detectedMedia.orEmpty().filter { it.format == "HLS" }
            val rawCandidates = (listOf(media) + fallbackMediaCandidates + detectedHls)
                .distinctBy { it.url }
                .take(8)

            val derivedCandidates = rawCandidates.flatMap { candidate ->
                val u = candidate.url
                val derivedUrls = mutableListOf<String>()
                if (u.contains("720p", true) || u.contains("360p", true) || u.contains("1080p", true) || u.contains("480p", true) || u.contains("index-v", true)) {
                    val replacedMaster = u.replace(Regex("/(?:\\d{3,4}p|index-v\\d+-a\\d+|stream_\\d+)/[a-zA-Z0-9_.-]+\\.m3u8", RegexOption.IGNORE_CASE), "/master.m3u8")
                    val replacedIndex = u.replace(Regex("/(?:\\d{3,4}p|index-v\\d+-a\\d+|stream_\\d+)/[a-zA-Z0-9_.-]+\\.m3u8", RegexOption.IGNORE_CASE), "/index.m3u8")
                    val replacedPlaylist = u.replace(Regex("/(?:\\d{3,4}p|index-v\\d+-a\\d+|stream_\\d+)/[a-zA-Z0-9_.-]+\\.m3u8", RegexOption.IGNORE_CASE), "/playlist.m3u8")
                    if (replacedMaster != u) derivedUrls.add(replacedMaster)
                    if (replacedIndex != u) derivedUrls.add(replacedIndex)
                    if (replacedPlaylist != u) derivedUrls.add(replacedPlaylist)
                }
                derivedUrls.map { candidate.copy(url = it) }
            }

            val candidates = (rawCandidates + derivedCandidates).distinctBy { it.url }.take(12)
            for (candidate in candidates) {
                val candidateReferer = candidate.requestReferer
                    .takeIf(BrowserMediaCoordinator::isSafeHttpReferer) ?: fallbackReferer
                try {
                    val response = fetchGeckoResource(
                        candidate.url,
                        privateMode,
                        candidateReferer,
                        requestHeadersJson = candidate.requestHeadersJson,
                    )
                    val body = response.body ?: throw java.io.IOException("Playlist response has no data")
                    if (response.statusCode !in 200..299) {
                        body.close()
                        throw java.io.IOException("Playlist returned HTTP ${response.statusCode}")
                    }
                    val candidateText = readBoundedMediaManifest(body)
                    val candidateVariants = BrowserManifestParser.parseHlsVariants(
                        candidateText,
                        candidate.url,
                        BrowserViewModel.MAX_HLS_VARIANTS,
                    )
                    val candidateAudioVariants = BrowserManifestParser.parseHlsAudioVariants(candidateText, candidate.url)
                    val hasMasterQualities = candidateVariants.any { it.label != "Source playlist" }
                    val score = (if (hasMasterQualities) 1_000_000 else 0) + candidateVariants.size
                    if (score > selectedScore) {
                        selectedMedia = candidate
                        selectedText = candidateText
                        selectedReferer = candidateReferer
                        selectedVariants = candidateVariants
                        selectedAudioVariants = candidateAudioVariants
                        selectedScore = score
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    lastPlaylistError = error
                }
            }
            val sourceMedia = selectedMedia
                ?: throw (lastPlaylistError ?: java.io.IOException("No usable HLS playlist was detected"))
            val text = selectedText ?: throw java.io.IOException("The HLS playlist response was empty")
            val referer = selectedReferer
            val urlDuration = Regex("(?:[?&/])dur[/=](\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE)
                .find(sourceMedia.url)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            val promptDuration = _socialMediaDownloadPrompt.value?.videoFormats?.firstNotNullOfOrNull { it.rawMedia?.durationSeconds }
                ?: _socialMediaDownloadPrompt.value?.musicFormats?.firstNotNullOfOrNull { it.rawMedia?.durationSeconds }
            val durationSeconds = sourceMedia.durationSeconds?.takeIf { it > 0L }?.toDouble()
                ?: urlDuration?.takeIf { it > 0.0 }
                ?: promptDuration?.takeIf { it > 0L }?.toDouble()
                ?: activeTab?.detectedMedia?.firstNotNullOfOrNull { it.durationSeconds?.takeIf { d -> d > 0L } }?.toDouble()
            val sourcePlaylistOnly = selectedVariants.singleOrNull()?.label == "Source playlist"
            val leafEstimate = if (sourcePlaylistOnly) {
                estimateHlsLeafSize(text, sourceMedia.url, privateMode, referer, sourceMedia.requestHeadersJson)
            } else null
            val resolvedDurationSeconds = durationSeconds ?: leafEstimate?.durationSeconds
            val audioVariants = selectedAudioVariants.map { audio ->
                audio.copy(estimatedSizeBytes = estimateAdaptiveSizeBytes(audio.bandwidth, 0, resolvedDurationSeconds))
            }
            val parsedVariants = selectedVariants.map { variant ->
                if (variant.label == "Source playlist") {
                    val actualWidth = variant.width.takeIf { it > 0 } ?: sourceMedia.width
                    val actualHeight = variant.height.takeIf { it > 0 } ?: sourceMedia.height
                    val actualBandwidth = if (leafEstimate?.bandwidth != null && leafEstimate.bandwidth > 0L) leafEstimate.bandwidth else (if (variant.bandwidth > 0L) variant.bandwidth else fallbackBitrateForHeight(actualHeight))
                    val actualResolution = BrowserManifestParser.formatHlsResolution(actualWidth, actualHeight)
                    val actualLabel = when {
                        actualResolution != null && actualBandwidth > 0L -> "$actualResolution · ${BrowserManifestParser.formatBitrate(actualBandwidth)}"
                        actualResolution != null -> "$actualResolution · Original"
                        else -> variant.label
                    }
                    variant.copy(
                        label = actualLabel,
                        bandwidth = actualBandwidth,
                        width = actualWidth,
                        height = actualHeight,
                        estimatedSizeBytes = leafEstimate?.sizeBytes
                            ?: estimateAdaptiveSizeBytes(actualBandwidth, actualHeight, resolvedDurationSeconds),
                    )
                } else {
                    val actualHeight = variant.height.takeIf { it > 0 } ?: sourceMedia.height
                    val actualBandwidth = if (variant.bandwidth > 0L) variant.bandwidth else fallbackBitrateForHeight(actualHeight)
                    variant.copy(
                        bandwidth = actualBandwidth,
                        estimatedSizeBytes = estimateAdaptiveSizeBytes(actualBandwidth, actualHeight, resolvedDurationSeconds),
                    )
                }
            }
            val audioOnlyVariants = audioVariants.map { audio ->
                HlsVariant(
                    url = audio.url,
                    label = "Audio only · ${audio.label}",
                    bandwidth = audio.bandwidth,
                    estimatedSizeBytes = audio.estimatedSizeBytes,
                    isAudioOnly = true,
                )
            }
            val filteredParsedVariants = parsedVariants.filter { it.height >= 360 || it.height == 0 }
            val selectableVariants = if (sourcePlaylistOnly && audioOnlyVariants.isNotEmpty()) {
                audioOnlyVariants
            } else filteredParsedVariants + audioOnlyVariants

            val hlsPrompt = HlsVariantPrompt(
                title = cleanMediaDisplayTitle(sourceMedia.title)
                    .ifBlank { Uri.parse(sourceMedia.url).host.orEmpty().ifBlank { "Video" } },
                sourceUrl = sourceMedia.url,
                privateMode = privateMode,
                variants = selectableVariants,
                audioVariants = audioVariants,
                pageUrl = pageUrl,
                requestReferer = referer,
                requestHeadersJson = sourceMedia.requestHeadersJson,
                durationSeconds = resolvedDurationSeconds?.takeIf { it.isFinite() && it > 0.0 }
                    ?.toLong()?.takeIf { it > 0L },
                thumbnailUrl = sourceMedia.thumbnailUrl?.takeIf(BrowserMediaCoordinator::isSafeHttpUrl),
            )
            _hlsVariantPrompt.value = hlsPrompt
            if (websiteCornerFlow) {
                _websiteVideoDownloadPrompt.value = WebsiteVideoDownloadPrompt(
                    title = hlsPrompt.title,
                    pageUrl = pageUrl,
                    mediaItems = emptyList(),
                    privateMode = privateMode,
                    hlsPrompt = hlsPrompt,
                    thumbnailUrl = hlsPrompt.thumbnailUrl,
                )
            } else {
                val carriedMedia = _socialMediaDownloadPrompt.value
                    ?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.pageUrl, pageUrl) }
                    ?.let { prompt -> (prompt.videoFormats + prompt.musicFormats).mapNotNull { it.rawMedia } }
                    .orEmpty()
                buildAndShowSocialMediaPrompt(
                    title = hlsPrompt.title,
                    pageUrl = pageUrl,
                    detectedMediaList = carriedMedia,
                    hlsPrompt = hlsPrompt,
                    thumbnailUrl = hlsPrompt.thumbnailUrl,
                    isResolving = false,
                )
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (request == mediaPreparationRevision && fallbackDashCandidate != null) {
                prepareDashDownload(
                    fallbackDashCandidate,
                    privateMode,
                    websiteCornerFlow = websiteCornerFlow,
                    requestRefererOverride = fallbackDashCandidate.requestReferer,
                )
                return@launch
            }
            if (request == mediaPreparationRevision && media.url.isNotBlank()) {
                val fallbackHeight = media.height.takeIf { it > 0 } ?: 720
                val fallbackBandwidth = media.bitrate?.takeIf { it > 0L } ?: fallbackBitrateForHeight(fallbackHeight)
                val fallbackDurationSecs = media.durationSeconds?.takeIf { it > 0L }
                    ?: activeTab?.detectedMedia?.firstNotNullOfOrNull { it.durationSeconds?.takeIf { d -> d > 0L } }
                val fallbackEstimatedBytes = estimateAdaptiveSizeBytes(fallbackBandwidth, fallbackHeight, fallbackDurationSecs?.toDouble())
                val resLabel = BrowserManifestParser.formatHlsResolution(media.width, fallbackHeight) ?: "${fallbackHeight}p"
                val fallbackLabel = "$resLabel · ${BrowserManifestParser.formatBitrate(fallbackBandwidth)}"

                val fallbackVariant = HlsVariant(
                    url = media.url,
                    label = fallbackLabel,
                    bandwidth = fallbackBandwidth,
                    height = fallbackHeight,
                    width = media.width,
                    estimatedSizeBytes = fallbackEstimatedBytes,
                    isAudioOnly = false,
                )
                val fallbackPrompt = HlsVariantPrompt(
                    title = cleanMediaDisplayTitle(media.title)
                        .ifBlank { Uri.parse(media.url).host.orEmpty().ifBlank { "Video" } },
                    sourceUrl = media.url,
                    privateMode = privateMode,
                    variants = listOf(fallbackVariant),
                    audioVariants = emptyList(),
                    pageUrl = pageUrl,
                    requestReferer = media.requestReferer.ifBlank { pageUrl },
                    requestHeadersJson = media.requestHeadersJson,
                    durationSeconds = fallbackDurationSecs,
                    thumbnailUrl = media.thumbnailUrl?.takeIf(BrowserMediaCoordinator::isSafeHttpUrl),
                )
                _hlsVariantPrompt.value = fallbackPrompt
                if (websiteCornerFlow) {
                    _websiteVideoDownloadPrompt.value = WebsiteVideoDownloadPrompt(
                        title = fallbackPrompt.title,
                        pageUrl = pageUrl,
                        mediaItems = emptyList(),
                        privateMode = privateMode,
                        hlsPrompt = fallbackPrompt,
                        thumbnailUrl = fallbackPrompt.thumbnailUrl,
                    )
                } else {
                    buildAndShowSocialMediaPrompt(
                        title = fallbackPrompt.title,
                        pageUrl = pageUrl,
                        detectedMediaList = emptyList(),
                        hlsPrompt = fallbackPrompt,
                        thumbnailUrl = fallbackPrompt.thumbnailUrl,
                        isResolving = false,
                    )
                }
            } else {
                val failureMessage = "Couldn't load video qualities: ${error.message ?: "source unavailable"}"
                _downloadMessage.value = failureMessage
                _socialMediaDownloadPrompt.value
                    ?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.pageUrl, pageUrl) }
                    ?.let { _socialMediaDownloadPrompt.value = it.copy(isResolving = false, resolutionMessage = failureMessage) }
                if (websiteCornerFlow) {
                    val current = _websiteVideoDownloadPrompt.value
                    if (current != null) _websiteVideoDownloadPrompt.value = current.copy(isLoading = false)
                }
            }
        } finally {
            if (request == mediaPreparationRevision) _mediaPreparation.value = null
        }
    }
}

internal fun BrowserViewModel.coordinateDismissHlsVariantPrompt() {
    cancelMediaPreparation()
    _hlsVariantPrompt.value = null
}

internal fun BrowserViewModel.coordinateChooseHlsVariant(
    prompt: HlsVariantPrompt,
    variant: HlsVariant,
    audio: HlsAudioVariant? = null,
    audioConversionBitrateKbps: Int = 0,
) {
    dismissHlsVariantPrompt()
    val request = mediaPreparationRevision
    val referer = prompt.requestReferer.ifBlank { prompt.pageUrl }
    _mediaPreparation.value = if (variant.isAudioOnly) "Preparing audio…" else "Preparing video…"
    mediaPreparationJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        try {
            require(variant.audioGroupId.isNullOrBlank() || audio?.groupId == variant.audioGroupId) {
                "This HLS quality requires a separate audio group that is no longer available."
            }
            suspend fun loadPlaylist(url: String, isAudio: Boolean): String {
                val response = fetchGeckoResource(
                    url,
                    prompt.privateMode,
                    referer,
                    requestHeadersJson = prompt.requestHeadersJson,
                )
                val body = response.body
                if (response.statusCode !in 200..299) {
                    body?.close()
                    val name = if (isAudio) "Audio playlist" else "Variant"
                    throw java.io.IOException("$name returned HTTP ${response.statusCode}")
                }
                val input = body ?: throw java.io.IOException(
                    if (isAudio) "Audio playlist has no data" else "Variant playlist has no data",
                )
                return readBoundedMediaManifest(input)
            }
            // Separate video and audio playlists can be validated independently, so overlap their network waits.
            val (text, audioText) = coroutineScope {
                val videoPlaylist = async(Dispatchers.IO) { loadPlaylist(variant.url, isAudio = false) }
                val audioPlaylist = audio?.let { selectedAudio ->
                    async(Dispatchers.IO) { loadPlaylist(selectedAudio.url, isAudio = true) }
                }
                videoPlaylist.await() to audioPlaylist?.await()
            }
            val isLiveRecording = text.lineSequence().map(String::trim).none { it.equals("#EXT-X-ENDLIST", true) }
            require(audioConversionBitrateKbps == 0 || !isLiveRecording) {
                "Audio-only conversion isn't available for live HLS streams."
            }
            require(!variant.isAudioOnly || !isLiveRecording) {
                "Live audio-only HLS recording isn't supported yet. Choose a video quality or an ended audio playlist."
            }
            val parsed = if (isLiveRecording) null else parseHlsMediaPlaylist(text, variant.url)
            var liveVideo: HlsLivePlaylistSnapshot? = null
            var liveAudio: HlsLivePlaylistSnapshot? = null
            if (isLiveRecording) {
                liveVideo = HlsLivePlaylistParser.parse(text, variant.url)
                if (!variant.audioGroupId.isNullOrBlank()) {
                    require(audio != null) {
                        "This live HLS quality uses a separate audio track, but its playlist couldn't be selected."
                    }
                }
                if (audio != null) {
                    val liveAudioText = audioText ?: throw java.io.IOException("Live audio playlist has no data")
                    liveAudio = HlsLivePlaylistParser.parse(liveAudioText, audio.url)
                    require(HlsLivePlaylistPairing.pair(liveVideo, liveAudio).isNotEmpty()) {
                        "Live HLS audio and video playlists don't currently share aligned PROGRAM-DATE-TIME segments."
                    }
                }
            } else requireNotNull(parsed).requireCompleteForDownload()
            if (audio != null && !isLiveRecording) {
                val vodAudioText = audioText ?: throw java.io.IOException("Audio playlist has no data")
                parseHlsMediaPlaylist(vodAudioText, audio.url).requireCompleteForDownload()
            }
            val needsMp4 = variant.isAudioOnly || liveAudio != null || liveVideo?.isFragmentedMp4 == true ||
                (liveVideo?.segments?.map { it.discontinuitySequence }?.distinct()?.size ?: 0) > 1 ||
                (!isLiveRecording && (
                    parsed?.initializationResource != null || parsed?.hasDiscontinuities == true ||
                        parsed?.hasChangingInitializationMaps == true || audio != null
                    ))
            val extension = if (needsMp4) "mp4" else "ts"
            val safeTitle = prompt.title.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().take(90)
                .ifBlank { if (variant.isAudioOnly) "HLS audio" else "HLS video" }
            val quality = variant.label.takeIf { it != "Source playlist" }
                ?.let { if (variant.isAudioOnly) it.substringAfter("Audio only ·", it) else it.substringBefore(" ·") }
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val fileName = if (audioConversionBitrateKbps > 0) {
                "${safeTitle}_Audio_${audioConversionBitrateKbps}kbps.m4a"
            } else listOfNotNull(safeTitle, quality).joinToString("_") + ".$extension"
            _pendingHlsDownload.value = PendingHlsDownload(
                id = "hls:${UUID.randomUUID()}",
                fileName = fileName,
                mimeType = when {
                    audioConversionBitrateKbps > 0 -> "audio/mp4"
                    variant.isAudioOnly -> "audio/mp4"
                    extension == "mp4" -> "video/mp4"
                    else -> "video/mp2t"
                },
                sourceUrl = variant.url,
                privateMode = prompt.privateMode,
                audioSourceUrl = audio?.url,
                pageUrl = prompt.pageUrl,
                estimatedSizeBytes = variant.estimatedSizeBytes,
                isLiveRecording = isLiveRecording,
                audioOnly = variant.isAudioOnly,
                requestReferer = referer,
                requestHeadersJson = prompt.requestHeadersJson,
                audioConversionBitrateKbps = audioConversionBitrateKbps,
            )
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val mediaKind = if (variant.isAudioOnly) "audio" else "video"
            _downloadMessage.value = "This $mediaKind can't be downloaded: ${error.message ?: "unsupported source"}"
        } finally {
            if (request == mediaPreparationRevision) _mediaPreparation.value = null
        }
    }
}

internal fun BrowserViewModel.coordinateCancelPendingHlsDownload() { _pendingHlsDownload.value = null }

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal fun BrowserViewModel.coordinatePrepareDashDownload(
    media: DetectedMedia,
    privateMode: Boolean,
    websiteCornerFlow: Boolean = false,
    requestRefererOverride: String? = null,
) {
    cancelMediaPreparation()
    val request = mediaPreparationRevision
    val pageUrl = activeTab?.url.orEmpty().ifBlank { media.url }
    val referer = requestRefererOverride?.takeIf(BrowserMediaCoordinator::isSafeHttpReferer) ?: pageUrl
    _mediaPreparation.value = "Loading video qualities…"
    mediaPreparationJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val response = fetchGeckoResource(media.url, privateMode, referer, requestHeadersJson = media.requestHeadersJson)
            val body = response.body ?: throw java.io.IOException("MPD response has no data")
            val text = readBoundedMediaManifest(body)
            if (response.statusCode !in 200..299) throw java.io.IOException("MPD returned HTTP ${response.statusCode}")
            val manifest = BrowserManifestParser.parseDashManifestModel(text, media.url)
            val clockOffsetUs = if (manifest.dynamic) {
                resolveDashClockOffsetUs(manifest, media.url, privateMode, referer, media.requestHeadersJson)
            } else 0L
            val parsed = BrowserManifestParser.parseDashManifest(manifest, BrowserManifestParser.currentDashTimeUs(clockOffsetUs), BrowserViewModel.MAX_DASH_PERIODS, BrowserViewModel.MAX_DASH_SEGMENTS)
            val durationSeconds = if (parsed.isDynamic) null else {
                val boundedPeriods = parsed.periods.map { it.durationUs }
                if (boundedPeriods.isNotEmpty() && boundedPeriods.all { it > 0L && it != androidx.media3.common.C.TIME_UNSET }) {
                    boundedPeriods.sumOf { it.toDouble() / 1_000_000.0 }
                } else parsed.durationUs.takeIf { it > 0L && it != androidx.media3.common.C.TIME_UNSET }
                    ?.div(1_000_000.0)
            }
            val dashPrompt = DashQualityPrompt(
                title = cleanMediaDisplayTitle(media.title)
                    .ifBlank { Uri.parse(media.url).host.orEmpty().ifBlank { "DASH video" } },
                sourceUrl = media.url,
                privateMode = privateMode,
                pageUrl = pageUrl,
                requestReferer = referer,
                requestHeadersJson = media.requestHeadersJson,
                videoOptions = parsed.video.filter { it.height >= 360 || it.height == 0 }.map {
                    DashQualityOption(
                        id = it.id,
                        label = it.label,
                        bandwidth = it.bandwidth,
                        estimatedSizeBytes = estimateAdaptiveSizeBytes(it.bandwidth, it.height, durationSeconds),
                        height = it.height,
                        mimeType = it.mimeType,
                        codecs = it.codecs,
                        language = it.language,
                        channelCount = it.channelCount,
                        isVideo = true,
                    )
                },
                audioOptions = parsed.audio.map {
                    DashQualityOption(
                        id = it.id,
                        label = it.label,
                        bandwidth = it.bandwidth,
                        estimatedSizeBytes = estimateAdaptiveSizeBytes(it.bandwidth, 0, durationSeconds),
                        mimeType = it.mimeType,
                        codecs = it.codecs,
                        language = it.language,
                        channelCount = it.channelCount,
                        isVideo = false,
                    )
                },
                isLiveRecording = parsed.isDynamic,
                periodCount = parsed.periods.size,
                thumbnailUrl = media.thumbnailUrl?.takeIf(BrowserMediaCoordinator::isSafeHttpUrl),
            )
            _dashQualityPrompt.value = dashPrompt
            if (websiteCornerFlow) {
                _websiteVideoDownloadPrompt.value = WebsiteVideoDownloadPrompt(
                    title = dashPrompt.title,
                    pageUrl = pageUrl,
                    mediaItems = emptyList(),
                    privateMode = privateMode,
                    dashPrompt = dashPrompt,
                    thumbnailUrl = dashPrompt.thumbnailUrl,
                )
            } else {
                val carriedMedia = _socialMediaDownloadPrompt.value
                    ?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.pageUrl, pageUrl) }
                    ?.let { prompt -> (prompt.videoFormats + prompt.musicFormats).mapNotNull { it.rawMedia } }
                    .orEmpty()
                buildAndShowSocialMediaPrompt(
                    title = dashPrompt.title,
                    pageUrl = pageUrl,
                    detectedMediaList = carriedMedia,
                    dashPrompt = dashPrompt,
                    thumbnailUrl = dashPrompt.thumbnailUrl,
                    isResolving = false,
                )
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val failureMessage = "Couldn't load video qualities: ${error.message ?: "source unavailable"}"
            _downloadMessage.value = failureMessage
            _socialMediaDownloadPrompt.value
                ?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.pageUrl, pageUrl) }
                ?.let { _socialMediaDownloadPrompt.value = it.copy(isResolving = false, resolutionMessage = failureMessage) }
            if (websiteCornerFlow) {
                val current = _websiteVideoDownloadPrompt.value
                if (current != null) _websiteVideoDownloadPrompt.value = current.copy(isLoading = false)
            }
        } finally {
            if (request == mediaPreparationRevision) _mediaPreparation.value = null
        }
    }
}

internal fun BrowserViewModel.coordinateCancelDashQualityPrompt() {
    cancelMediaPreparation()
    _dashQualityPrompt.value = null
}

internal fun BrowserViewModel.coordinateChooseDashQuality(
    prompt: DashQualityPrompt,
    video: DashQualityOption?,
    audio: DashQualityOption?,
    audioConversionBitrateKbps: Int = 0,
) {
    _dashQualityPrompt.value = null
    if (audioConversionBitrateKbps > 0 && prompt.isLiveRecording) {
        _downloadMessage.value = "Audio-only conversion isn't available for live DASH streams."
        return
    }
    if (video == null && audio == null) {
        _downloadMessage.value = "Choose a DASH audio or video representation."
        return
    }
    if (video == null && prompt.isLiveRecording) {
        _downloadMessage.value = "Live DASH audio-only recording isn't supported yet. Choose a video quality."
        return
    }
    val audioOnly = video == null
    val selectedVideo = video?.takeIf { it.isVideo }
    val selectedAudio = audio?.takeIf { !it.isVideo }
    if (video != null && selectedVideo == null) {
        _downloadMessage.value = "The selected DASH representation isn't a video track."
        return
    }
    if (audio != null && selectedAudio == null) {
        _downloadMessage.value = "The selected DASH representation isn't an audio track."
        return
    }
    if (audioOnly && selectedAudio == null) {
        _downloadMessage.value = "The selected DASH audio representation is unavailable."
        return
    }
    val safeTitle = prompt.title.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().take(90)
        .ifBlank { if (audioOnly) "DASH audio" else "DASH video" }
    val selectedOption = selectedVideo ?: requireNotNull(selectedAudio)
    val quality = selectedOption.label.substringBefore(" ·").replace(Regex("[^A-Za-z0-9._-]"), "_")
    fun qualityReference(option: DashQualityOption): org.json.JSONObject = org.json.JSONObject().apply {
        put("id", option.id)
        put("bandwidth", option.bandwidth)
        put("height", option.height)
        put("mimeType", option.mimeType)
        put("codecs", option.codecs)
        put("language", option.language)
        put("channelCount", option.channelCount)
        put("isVideo", option.isVideo)
    }
    val plan = org.json.JSONObject().apply {
        put("mpd", prompt.sourceUrl)
        put("page", prompt.requestReferer.ifBlank { prompt.pageUrl })
        put("video", selectedVideo?.id ?: "")
        put("audio", selectedAudio?.id ?: "")
        put("audioOnly", audioOnly)
        selectedVideo?.let { put("videoReference", qualityReference(it)) }
        selectedAudio?.let { put("audioReference", qualityReference(it)) }
        put("mode", if (prompt.isLiveRecording) "live" else "vod")
    }.toString()
    _pendingDashDownload.value = PendingDashDownload(
        id = "dash:${UUID.randomUUID()}",
        fileName = when {
            audioConversionBitrateKbps > 0 -> "${safeTitle}_Audio_${audioConversionBitrateKbps}kbps.m4a"
            audioOnly -> "${safeTitle}_Audio_${quality}.mp4"
            else -> "${safeTitle}_${quality}.mp4"
        },
        privateMode = prompt.privateMode,
        plan = plan,
        estimatedSizeBytes = if (audioOnly) selectedAudio?.estimatedSizeBytes
            else selectedVideo?.estimatedSizeBytes?.let { it + (selectedAudio?.estimatedSizeBytes ?: 0L) },
        isLiveRecording = prompt.isLiveRecording,
        periodCount = prompt.periodCount,
        audioOnly = audioOnly,
        requestReferer = prompt.requestReferer,
        requestHeadersJson = prompt.requestHeadersJson,
        audioConversionBitrateKbps = audioConversionBitrateKbps,
    )
}

internal fun BrowserViewModel.coordinateCancelPendingDashDownload() { _pendingDashDownload.value = null }

@Suppress("UnusedReceiverParameter", "unused")
internal fun BrowserViewModel.coordinateMuxAudioAndVideoTracks(videoFile: File, audioFile: File, outputFile: File): Boolean {
    return try {
        MediaTrackMuxer.muxDashTracks(videoFile, audioFile, outputFile)
        true
    } catch (e: Exception) {
        android.util.Log.e("EspiumMuxer", "Failed to mux audio and video tracks", e)
        false
    }
}

internal fun BrowserViewModel.coordinateSavePendingDashDownload(destination: Uri? = null) {
    val pending = _pendingDashDownload.value ?: return
    _pendingDashDownload.value = null
    val job = DownloadRuntime.scope.launch(start = CoroutineStart.LAZY) {
        DownloadRuntime.recoverOnce { repository.recoverInterruptedDownloads() }
        val context = getApplication<Application>()
        val resolver = context.contentResolver
        var targetUri = destination
        var mediaStorePending = false
        var taskCreated = false
        val outputMime = if (pending.audioOnly || pending.audioConversionBitrateKbps > 0) "audio/mp4" else "video/mp4"
        val subfolder = DownloadFileManager.espiumDownloadFolder(outputMime, pending.fileName)
        try {
            if (targetUri == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, pending.fileName)
                    put(MediaStore.Downloads.MIME_TYPE, outputMime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Espium/$subfolder")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                targetUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Couldn't create a file in Downloads/Espium/$subfolder")
                mediaStorePending = true
            } else if (targetUri == null) {
                val root = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IllegalStateException("Device storage is unavailable")
                targetUri = Uri.fromFile(File(File(root, "Espium/$subfolder").apply { mkdirs() }, pending.fileName))
            }
            val uri = targetUri ?: throw IllegalStateException("No save location was selected")
            val temporaryPath = File(context.filesDir, "downloads/${pending.id.removePrefix("dash:")}.dash").absolutePath
            val entry = DownloadEntry(
                id = pending.id, fileName = pending.fileName, mimeType = BrowserViewModel.DASH_DOWNLOAD_MIME,
                uri = uri.toString(), storageLocation = if (destination != null) DownloadFileManager.downloadLocationLabel(destination) else "Downloads/Espium/$subfolder",
                sourceUrl = pending.plan, sizeBytes = 0L, downloadedAt = System.currentTimeMillis(),
                status = if (pending.isLiveRecording) DownloadStatus.CONNECTING else DownloadStatus.QUEUED,
                totalBytes = 0L, temporaryPath = temporaryPath,
                supportsResume = true, privateMode = pending.privateMode, progressPercent = 0,
                requestReferer = pending.requestReferer,
                requestHeadersJson = pending.requestHeadersJson,
                audioConversionBitrateKbps = pending.audioConversionBitrateKbps,
            )
            repository.upsertDownloadTask(entry)
            taskCreated = true
            DownloadForegroundService.start(
                context,
                pending.id,
                if (pending.isLiveRecording) "Recording live · ${pending.fileName}" else pending.fileName,
            )
            transferDashDownload(entry, mediaStorePending)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (!taskCreated && destination == null) targetUri?.let { runCatching { resolver.delete(it, null, null) } }
            repository.getDownloadTask(pending.id)?.takeIf {
                it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.CONNECTING)
            }?.let {
                repository.upsertDownloadTask(it.copy(status = DownloadStatus.FAILED, errorMessage = error.message.orEmpty()))
            }
            _downloadMessage.value = "DASH download failed: ${error.message ?: "couldn't save stream"}"
        } finally {
            DownloadForegroundService.stop(context, pending.id)
            currentCoroutineContext()[Job]?.let { downloadJobs.remove(pending.id, it) }
        }
    }
    downloadJobs[pending.id] = job
    job.start()
}

internal fun BrowserViewModel.coordinateSavePendingHlsDownload(destination: Uri? = null) {
    val pending = _pendingHlsDownload.value ?: return
    _pendingHlsDownload.value = null
    val job = DownloadRuntime.scope.launch(start = CoroutineStart.LAZY) {
        DownloadRuntime.recoverOnce { repository.recoverInterruptedDownloads() }
        val context = getApplication<Application>()
        val resolver = context.contentResolver
        var targetUri = destination
        var mediaStorePending = false
        var taskCreated = false
        val subfolder = DownloadFileManager.espiumDownloadFolder(pending.mimeType, pending.fileName)
        try {
            if (targetUri == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, pending.fileName)
                    put(MediaStore.Downloads.MIME_TYPE, pending.mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Espium/$subfolder")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                targetUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Couldn't create a file in Downloads/Espium/$subfolder")
                mediaStorePending = true
            } else if (targetUri == null) {
                val root = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IllegalStateException("Device storage is unavailable")
                targetUri = Uri.fromFile(File(File(root, "Espium/$subfolder").apply { mkdirs() }, pending.fileName))
            }
            val uri = targetUri ?: throw IllegalStateException("No save location was selected")
            val temporaryPath = File(context.filesDir, "downloads/${pending.id.removePrefix("hls:")}.hls").absolutePath
            val entry = DownloadEntry(
                id = pending.id, fileName = pending.fileName, mimeType = BrowserViewModel.HLS_DOWNLOAD_MIME,
                uri = uri.toString(), storageLocation = if (destination != null) DownloadFileManager.downloadLocationLabel(destination) else "Downloads/Espium/$subfolder",
                sourceUrl = org.json.JSONObject().apply {
                    put("video", pending.sourceUrl)
                    put("audio", pending.audioSourceUrl.orEmpty())
                    put("audioOnly", pending.audioOnly)
                    put("page", pending.requestReferer.ifBlank { pending.pageUrl })
                    put("mode", if (pending.isLiveRecording) "live" else "vod")
                }.toString(), sizeBytes = 0L, downloadedAt = System.currentTimeMillis(),
                status = if (pending.isLiveRecording) DownloadStatus.CONNECTING else DownloadStatus.QUEUED,
                totalBytes = 0L, temporaryPath = temporaryPath,
                supportsResume = true, privateMode = pending.privateMode, progressPercent = 0,
                requestReferer = pending.requestReferer,
                requestHeadersJson = pending.requestHeadersJson,
                audioConversionBitrateKbps = pending.audioConversionBitrateKbps,
            )
            repository.upsertDownloadTask(entry)
            taskCreated = true
            DownloadForegroundService.start(
                context,
                pending.id,
                if (pending.isLiveRecording) "Live recording · ${pending.fileName}" else pending.fileName,
            )
            transferHlsDownload(entry, mediaStorePending)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (!taskCreated && destination == null) targetUri?.let { runCatching { resolver.delete(it, null, null) } }
            repository.getDownloadTask(pending.id)?.takeIf {
                it.status in setOf(DownloadStatus.QUEUED, DownloadStatus.CONNECTING)
            }?.let {
                repository.upsertDownloadTask(it.copy(status = DownloadStatus.FAILED, errorMessage = error.message.orEmpty()))
            }
            _downloadMessage.value = "HLS download failed: ${error.message ?: "couldn't save stream"}"
        } finally {
            DownloadForegroundService.stop(context, pending.id)
            currentCoroutineContext()[Job]?.let { downloadJobs.remove(pending.id, it) }
        }
    }
    downloadJobs[pending.id] = job
    job.start()
}
