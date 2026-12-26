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

/** Media selection, shared-link resolution, prompt assembly, and social-media download flow. */
internal fun BrowserViewModel.coordinateShowDetectedMediaForActiveTab() {
    _detectedMediaSelection.value = null
    showSocialMediaDownloadPromptForTab()
}

/*
 * ====================================================================================
 * CRITICAL GENERIC WEBSITES MEDIA PIPELINE - DO NOT MODIFY WITHOUT EXPLICIT USER PERMISSION
 * ====================================================================================
 * Handles media prompt assembly, HLS/DASH preparation, and direct media downloads
 * for Generic Websites, general web pages, news sites, blogs, and streaming domains.
 * ====================================================================================
 */
internal fun BrowserViewModel.coordinateShowWebsiteVideoDownloadPrompt(tab: BrowserTab, detectedItems: List<DetectedMedia>) {
    cancelMediaPreparation()
    _hlsVariantPrompt.value = null
    _dashQualityPrompt.value = null
    _websiteVideoDownloadPrompt.value = null
    if (isYouTubeUrl(tab.url) || tab.url.contains("google.com/search", true) || tab.url.contains("bing.com/search", true)) {
        _socialMediaDownloadPrompt.value = null
        return
    }

    _socialMediaDownloadPrompt.value = null
    val items = detectedItems.ifEmpty { tab.detectedMedia }.filterNot { isYouTubeUrl(it.url) || it.title.contains("youtube", true) }
    val title = cleanMediaDisplayTitle(tab.title)
        .ifBlank { Uri.parse(tab.url).host.orEmpty().ifBlank { "Media download" } }
    val hlsCandidates = items.filter { it.format == "HLS" }
    val hls = hlsCandidates.lastOrNull()
    val dashCandidate = items.lastOrNull { it.format == "DASH" }
    val dash = if (hls == null) dashCandidate else null
    val directItems = items.filter { it.format != "HLS" && it.format != "DASH" }

    // Open the shared universal sheet immediately. Adaptive qualities are added when parsing finishes.
    buildAndShowSocialMediaPrompt(
        title = title,
        pageUrl = tab.url,
        detectedMediaList = directItems,
        isResolving = hls != null || dash != null,
        prepareAdaptiveStreams = false,
    )

    when {
        hls != null -> prepareHlsDownload(
            hls,
            tab.privateMode,
            requestRefererOverride = hls.requestReferer,
            fallbackMediaCandidates = hlsCandidates.asReversed().filterNot { it.url == hls.url }.take(3),
            fallbackDashCandidate = dashCandidate,
        )
        dash != null -> prepareDashDownload(dash, tab.privateMode, requestRefererOverride = dash.requestReferer)
    }
}

internal fun BrowserViewModel.coordinateDismissWebsiteVideoDownloadPrompt() {
    val prompt = _websiteVideoDownloadPrompt.value
    if (prompt?.hlsPrompt != null || prompt?.dashPrompt != null) {
        cancelMediaPreparation()
        _hlsVariantPrompt.value = null
        _dashQualityPrompt.value = null
    }
    _websiteVideoDownloadPrompt.value = null
}

internal fun BrowserViewModel.coordinateDownloadWebsiteVideoMedia(media: DetectedMedia) {
    val prompt = _websiteVideoDownloadPrompt.value ?: return
    if (media !in prompt.mediaItems || !isDownloadableDirectMedia(media, prompt.pageUrl)) {
        _downloadMessage.value = "This media item is no longer available on the page."
        return
    }
    _websiteVideoDownloadPrompt.value = null
    downloadDetectedMedia(media, prompt.privateMode)
}

internal fun BrowserViewModel.coordinateDownloadWebsiteHlsVariant(variant: HlsVariant) {
    val prompt = _websiteVideoDownloadPrompt.value?.hlsPrompt ?: return
    if (variant !in prompt.variants) {
        _downloadMessage.value = "This video quality is no longer available. Tap the download icon again."
        return
    }
    _websiteVideoDownloadPrompt.value = null
    chooseHlsVariant(prompt, variant, selectHlsAudioVariant(variant.audioGroupId, prompt.audioVariants))
}

internal fun BrowserViewModel.coordinateDownloadWebsiteDashQuality(option: DashQualityOption) {
    val prompt = _websiteVideoDownloadPrompt.value?.dashPrompt ?: return
    if (option !in prompt.videoOptions && option !in prompt.audioOptions) {
        _downloadMessage.value = "This media quality is no longer available. Tap the download icon again."
        return
    }
    _websiteVideoDownloadPrompt.value = null
    if (option.isVideo) {
        chooseDashQuality(prompt, option, prompt.audioOptions.maxByOrNull { it.bandwidth })
    } else {
        chooseDashQuality(prompt, null, option)
    }
}

internal fun BrowserViewModel.coordinateDismissDetectedMediaSelection() {
    _detectedMediaSelection.value = null
}

internal fun unwrapFacebookShimUrl(rawUrl: String): String {
    val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return rawUrl
    val host = uri.host.orEmpty().lowercase(Locale.ROOT)
    if (host == "l.facebook.com" || host == "lm.facebook.com" || host.endsWith(".facebook.com")) {
        val target = uri.getQueryParameter("u")
        if (!target.isNullOrBlank() && (target.startsWith("http://", true) || target.startsWith("https://", true))) {
            return target
        }
    }
    return rawUrl
}

internal fun BrowserViewModel.coordinateOpenSharedMediaUrl(url: String) {
    val unwrappedUrl = unwrapFacebookShimUrl(url.trim())
    val normalizedUrl = runCatching {
        Uri.parse(unwrappedUrl).takeIf { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() }?.toString()
    }.getOrNull() ?: run {
        _downloadMessage.value = "This shared link is not a valid web address."
        return
    }
    _websiteVideoDownloadPrompt.value = null
    _socialMediaDownloadPrompt.value = null
    navigate(normalizedUrl)
    if (isYouTubeUrl(normalizedUrl)) return
    val host = runCatching { Uri.parse(normalizedUrl).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")
    val title = if (host.isNotBlank()) "Media from $host" else "Shared Video"
    buildAndShowSocialMediaPrompt(
        title = title,
        pageUrl = normalizedUrl,
        sourceName = host.ifBlank { "Shared media" },
        isResolving = true,
        resolutionMessage = null,
    )
    resolveSharedMediaStreams(normalizedUrl, activeTabId.value)
}

internal fun BrowserViewModel.coordinateResolveSharedMediaStreams(pageUrl: String, tabId: Long) {
    if (isYouTubeUrl(pageUrl)) return
    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        repeat(40) {
            val tab = _tabs.value.firstOrNull { it.id == tabId }
            val detectedMedia = tab?.detectedMedia.orEmpty().filterNot { isYouTubeUrl(it.url) }
            val media = detectedMedia.filter { isDownloadableDirectMedia(it, pageUrl) }
            val clearHls = detectedMedia.lastOrNull {
                it.format == "HLS"
            }
            val clearDash = detectedMedia.lastOrNull {
                it.format == "DASH"
            }
            val hasDirectVideo = media.any(::isDirectVideoMedia)
            if (hasDirectVideo || clearHls != null || clearDash != null || media.isNotEmpty()) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    _mediaPreparation.value = null
                    val host = runCatching { Uri.parse(pageUrl).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")
                    val defaultTitle = if (host.isNotBlank()) "Media from $host" else "Shared Video"
                    val source = host.ifBlank { "Shared media" }
                    val realTitle = tab?.title?.takeIf { it.isNotBlank() && !it.startsWith("http", true) }
                        ?.removeSuffix(" | Facebook")?.removeSuffix(" • Instagram")?.trim()
                        ?: defaultTitle
                    when {
                        clearHls != null -> prepareHlsDownload(
                            clearHls,
                            tab?.privateMode ?: false,
                            websiteCornerFlow = false,
                            fallbackDashCandidate = clearDash,
                        )
                        clearDash != null -> prepareDashDownload(clearDash, tab?.privateMode ?: false, websiteCornerFlow = false)
                        hasDirectVideo || media.isNotEmpty() -> buildAndShowSocialMediaPrompt(
                            title = realTitle,
                            pageUrl = pageUrl,
                            detectedMediaList = media,
                            sourceName = source,
                            isResolving = false,
                            resolutionMessage = null,
                        )
                    }
                }
                return@launch
            }
            kotlinx.coroutines.delay(200)
        }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            _mediaPreparation.value = null
            val host = runCatching { Uri.parse(pageUrl).host.orEmpty().lowercase().removePrefix("www.") }.getOrDefault("")
            val defaultTitle = if (host.isNotBlank()) "Media from $host" else "Shared Video"
            val source = host.ifBlank { "Shared media" }
            val isX = host == "x.com" || host.endsWith(".x.com") || host == "twitter.com" || host.endsWith(".twitter.com")
            buildAndShowSocialMediaPrompt(
                title = defaultTitle,
                pageUrl = pageUrl,
                sourceName = source,
                isResolving = false,
                resolutionMessage = if (isX) {
                    "Play the video on X, then tap its in-page download icon. X usually exposes quality streams after playback starts."
                } else {
                    "No playable stream is available yet. Start the video, then tap its in-page download icon to check again."
                },
            )
        }
    }
}

internal fun BrowserViewModel.coordinateIsDownloadableDirectMedia(media: DetectedMedia, pageUrl: String): Boolean {
    return BrowserMediaCoordinator.isSafeHttpUrl(media.url) && media.url != pageUrl &&
            media.format.uppercase(Locale.ROOT) !in setOf("HLS", "DASH")
}

internal fun BrowserViewModel.coordinateIsDirectVideoMedia(media: DetectedMedia): Boolean = media.hasVideo != false && (
    media.mimeType.startsWith("video/", ignoreCase = true) ||
        media.format.uppercase(Locale.ROOT) in setOf("MP4", "WEBM", "MKV", "MOV", "AVI", "3GP", "MPEG", "FLV", "OGV", "TS", "M2TS", "VOB", "M4V")
    )

internal fun BrowserViewModel.coordinatePlayInAppVideo(url: String, title: String) {
    _activePlayerMedia.value = ActivePlayerMedia(url = url, title = title)
}

internal fun BrowserViewModel.coordinateDismissInAppPlayer() {
    _activePlayerMedia.value = null
}

internal fun BrowserViewModel.coordinateShowSocialMediaDownloadPromptForTab() {
    val tab = activeTab ?: return
    if (isYouTubeUrl(tab.url)) {
        cancelMediaPreparation()
        _websiteVideoDownloadPrompt.value = null
        _socialMediaDownloadPrompt.value = null
        return
    }
    val title = cleanMediaDisplayTitle(tab.title)
        .ifBlank { Uri.parse(tab.url).host.orEmpty().ifBlank { "Media download" } }
    resolveSharedMediaStreams(tab.url, tab.id)

    val allowedMedia = tab.detectedMedia.filterNot { isYouTubeUrl(it.url) }
    val clearHls = allowedMedia.lastOrNull {
        it.format == "HLS"
    }
    val clearDash = allowedMedia.lastOrNull {
        it.format == "DASH"
    }

    when {
        clearHls != null -> prepareHlsDownload(
            clearHls,
            tab.privateMode,
            websiteCornerFlow = false,
            fallbackDashCandidate = clearDash,
        )
        clearDash != null -> prepareDashDownload(clearDash, tab.privateMode, websiteCornerFlow = false)
        else -> buildAndShowSocialMediaPrompt(
            title = title,
            pageUrl = tab.url,
            detectedMediaList = tab.detectedMedia,
            isResolving = false,
            resolutionMessage = null,
        )
    }
}

internal fun BrowserViewModel.coordinateExtractResolutionHeight(label: String): Int {
    val explicit = Regex("(?:^|\\D)(\\d{3,4})(?:p|\\b)", RegexOption.IGNORE_CASE)
        .find(label)?.groupValues?.getOrNull(1)?.toIntOrNull()
    if (explicit != null) return explicit
    return when {
        label.contains("4K", ignoreCase = true) -> 2160
        label.contains("2K", ignoreCase = true) -> 1440
        else -> 0
    }
}

internal fun BrowserViewModel.coordinateExtractBitrateKbps(label: String): Int {
    val match = Regex("(\\d+(?:\\.\\d+)?)\\s*(Mbps|kbps)", RegexOption.IGNORE_CASE).find(label) ?: return 0
    val amount = match.groupValues[1].toDoubleOrNull() ?: return 0
    val kbps = if (match.groupValues[2].equals("Mbps", true)) amount * 1000.0 else amount
    return kbps.takeIf { it.isFinite() && it > 0.0 && it <= Int.MAX_VALUE }?.toInt() ?: 0
}

internal fun BrowserViewModel.coordinateActualFormatBitrate(format: SocialMediaFormat): Long {
    format.hlsVariant?.bandwidth?.takeIf { it > 0L }?.let { return it }
    format.dashOption?.bandwidth?.takeIf { it > 0L }?.let { return it }
    val media = format.rawMedia ?: return 0L
    media.bitrate?.takeIf { it > 0L }?.let { return it }
    val bytes = media.sizeBytes?.takeIf { it > 0L } ?: return 0L
    val seconds = media.durationSeconds?.takeIf { it > 0L } ?: return 0L
    return ((bytes.toDouble() * 8.0) / seconds)
        .takeIf { it.isFinite() && it > 0.0 && it < Long.MAX_VALUE }?.toLong() ?: 0L
}

/**
 * CRITICAL MEDIA PIPELINE - DO NOT MODIFY OR ALTER STREAM RESOLUTION WITHOUT EXTREME CAUTION.
 * Builds the universal download prompt for Twitter/X, Facebook, Instagram, TikTok and web media.
 */
/*
 * ====================================================================================
 * CRITICAL SOCIAL MEDIA EXTRACTOR & PROMPT PIPELINE (FACEBOOK / INSTAGRAM / X / TIKTOK)
 * DO NOT MODIFY WITHOUT EXPLICIT USER PERMISSION
 * ====================================================================================
 * Builds multi-quality social media prompts, adaptive audio choices,
 * and page/OpenGraph thumbnail resolution for Facebook, Instagram, X, TikTok & web media.
 * ====================================================================================
 */
internal fun BrowserViewModel.coordinateBuildAndShowSocialMediaPrompt(
    title: String,
    pageUrl: String,
    detectedMediaList: List<DetectedMedia> = emptyList(),
    hlsPrompt: HlsVariantPrompt? = null,
    dashPrompt: DashQualityPrompt? = null,
    thumbnailUrl: String? = null,
    sourceName: String? = null,
    isResolving: Boolean = false,
    resolutionMessage: String? = null,
    prepareAdaptiveStreams: Boolean = true,
) {
    if (isYouTubeUrl(pageUrl)) {
        cancelMediaPreparation()
        _socialMediaDownloadPrompt.value = null
        return
    }
    val detectedForPrompt = (detectedMediaList.ifEmpty { activeTab?.detectedMedia.orEmpty() })
        .filterNot { isYouTubeUrl(it.url) }
    if (prepareAdaptiveStreams && hlsPrompt == null && dashPrompt == null) {
        val clearHls = detectedForPrompt.lastOrNull {
            it.format == "HLS"
        }
        if (clearHls != null) {
            val clearDash = detectedForPrompt.lastOrNull {
                it.format == "DASH"
            }
            prepareHlsDownload(
                clearHls,
                activeTab?.privateMode ?: false,
                websiteCornerFlow = false,
                fallbackDashCandidate = clearDash,
            )
            return
        }
        val clearDash = detectedForPrompt.lastOrNull {
            it.format == "DASH"
        }
        if (clearDash != null) {
            prepareDashDownload(clearDash, activeTab?.privateMode ?: false, websiteCornerFlow = false)
            return
        }
    }

    val safeMediaList = detectedMediaList
        .filter { media ->
            BrowserMediaCoordinator.isSafeHttpUrl(media.url) && !isYouTubeUrl(media.url) && media.url != pageUrl &&
                    media.format.uppercase(Locale.ROOT) !in setOf("HLS", "DASH")
        }
        .filterNot { media ->
            val size = media.sizeBytes ?: 0L
            val bitrate = media.bitrate ?: 0L
            val height = media.height
            val isJunkSize = size in 1L..50_000L
            val isZeroBitrateJunk = bitrate == 0L && size in 1L..100_000L
            val isTinyHeightJunk = height in 1..144 && size in 1L..200_000L
            val isInitOrBeaconPath = media.url.contains("/init.mp4", true) ||
                media.url.contains("beacon", true) || media.url.contains("tracking", true)
            val isUnparsedRawWithAdaptiveAvailable = (hlsPrompt != null || dashPrompt != null) && height == 0
            isJunkSize || isZeroBitrateJunk || isTinyHeightJunk || isInitOrBeaconPath || isUnparsedRawWithAdaptiveAvailable
        }
        .distinctBy { BrowserMediaCoordinator.detectedMediaIdentity(it) }
    val musicFormats = mutableListOf<SocialMediaFormat>()
    val videoFormats = mutableListOf<SocialMediaFormat>()

    if (hlsPrompt != null && hlsPrompt.variants.isNotEmpty()) {
        hlsPrompt.variants.forEach { variant ->
            val label = if (variant.isAudioOnly) {
                variant.label.substringAfter("Audio only ·", variant.label).substringBefore(" ·").ifBlank { "Audio" }
            } else variant.label.substringBefore(" ·").ifBlank { if (variant.height > 0) "${variant.height}p" else "Quality unknown" }
            val videoTitle = label.takeIf { it.isNotBlank() && !it.equals("Source playlist", true) }
                ?: "Original quality"
            val bitrateStr = variant.bandwidth.takeIf { it > 0L }?.let(BrowserManifestParser::formatBitrate)
            val resolutionStr = if (variant.isAudioOnly) null
                else BrowserManifestParser.formatHlsResolution(variant.width, variant.height)
            val durationStr = if (variant.isAudioOnly) null else hlsPrompt.durationSeconds?.let(::formatHlsDuration)
            val desc = listOfNotNull(
                bitrateStr,
                resolutionStr,
                durationStr,
            ).joinToString(" · ")
            val badge = if (variant.height in 1..144) "Low" else null
            val calculatedSize = variant.estimatedSizeBytes?.takeIf { it > 0L }
            val format = SocialMediaFormat(
                    id = "hls:${variant.url}|${variant.height}|${variant.bandwidth}|${variant.audioGroupId.orEmpty()}|${variant.isAudioOnly}",
                    category = "VIDEO",
                    title = videoTitle,
                    description = desc.takeIf(String::isNotBlank),
                    badge = badge,
                    format = "HLS",
                    qualityLabel = label,
                    estimatedSizeBytes = calculatedSize,
                    isAudio = false,
                    hlsVariant = variant,
                    hlsAudioVariant = selectHlsAudioVariant(variant.audioGroupId, hlsPrompt.audioVariants),
                    directUrl = variant.url,
                )
            if (variant.isAudioOnly) {
                val audioDetails = variant.label.substringAfter("Audio only ·", "").trim()
                val audioDescription = listOfNotNull(
                    audioDetails.takeIf(String::isNotBlank),
                    variant.bandwidth.takeIf { it > 0L }?.let(BrowserManifestParser::formatBitrate),
                ).joinToString(" · ").ifBlank { "HLS audio track" }
                musicFormats.add(format.copy(
                    category = "AUDIO",
                    title = "Audio only · ${label.ifBlank { variant.label }}",
                    description = audioDescription,
                    isAudio = true,
                ))
            } else videoFormats.add(format)
        }
    }

    if (dashPrompt != null && dashPrompt.videoOptions.isNotEmpty()) {
        dashPrompt.videoOptions.forEach { option ->
            val label = option.label.substringBefore(" ·").ifBlank { "Quality unknown" }
            val height = extractResolutionHeight(label)
            val bitrateStr = BrowserManifestParser.formatBitrate(option.bandwidth)
            val audioSize = dashPrompt.audioOptions.maxByOrNull { it.bandwidth }
                ?.estimatedSizeBytes?.takeIf { it > 0L }
            val calculatedSize = option.estimatedSizeBytes?.takeIf { it > 0L }?.let { videoSize ->
                if (audioSize == null) videoSize else runCatching { Math.addExact(videoSize, audioSize) }.getOrNull()
            }
            videoFormats.add(
                SocialMediaFormat(
                    id = "dash:${option.id}",
                    category = "VIDEO",
                    title = if (height > 0) "MP4 ($label)" else "MP4 · quality unknown",
                    description = listOfNotNull(
                        option.bandwidth.takeIf { it > 0L }?.let(BrowserManifestParser::formatBitrate),
                        option.codecs.takeIf(String::isNotBlank),
                        "DASH video",
                    ).joinToString(" · "),
                    badge = null,
                    format = "MP4",
                    qualityLabel = label,
                    estimatedSizeBytes = calculatedSize,
                    isAudio = false,
                    dashOption = option,
                    directUrl = dashPrompt.sourceUrl,
                )
            )
        }
    }

    if (dashPrompt != null) {
        dashPrompt.audioOptions.forEach { option ->
            val label = option.label.substringBefore(" ·").ifBlank { "Audio" }
            musicFormats.add(
                SocialMediaFormat(
                    id = "dash-audio:${option.id}",
                    category = "AUDIO",
                    title = "Audio only · $label",
                    description = listOfNotNull(
                        option.bandwidth.takeIf { it > 0L }?.let(BrowserManifestParser::formatBitrate),
                        option.language.takeIf(String::isNotBlank),
                        option.channelCount.takeIf { it > 0 }?.let { "$it ch" },
                        option.codecs.takeIf(String::isNotBlank),
                    ).joinToString(" · ").ifBlank { "DASH audio track" },
                    format = "MP4",
                    qualityLabel = label,
                    estimatedSizeBytes = option.estimatedSizeBytes?.takeIf { it > 0L },
                    isAudio = true,
                    dashOption = option,
                    directUrl = dashPrompt.sourceUrl,
                ),
            )
        }
    }

    if (safeMediaList.isNotEmpty()) {
        safeMediaList.forEach { media ->
            val isAudioStream = (media.hasVideo == false && media.hasAudio == true) ||
                media.streamType.contains("audio", true) || media.kind.equals("audio", true) ||
                media.mimeType.startsWith("audio/") || media.format in setOf("MP3", "M4A", "AAC", "OGG", "FLAC", "WAV")
            if (isAudioStream) {
                val qLabel = media.formatId?.takeIf { it.isNotBlank() }
                    ?: media.bitrate?.takeIf { it > 0L }?.let { BrowserManifestParser.formatBitrate(it) }
                    ?: "Original"
                val calculatedSize = media.sizeBytes?.takeIf { it > 0L }
                musicFormats.add(
                    SocialMediaFormat(
                        id = BrowserMediaCoordinator.detectedMediaIdentity(media),
                        category = if (media.format == "M4A") "Fast" else "Classic MP3",
                        title = "${media.format.uppercase(Locale.ROOT)} audio · $qLabel",
                        description = listOfNotNull(
                            if (media.hasVideo == false) "Audio-only stream" else "Audio stream",
                            media.language,
                            media.audioCodec,
                            media.mimeType.takeIf(String::isNotBlank),
                        ).joinToString(" · "),
                        badge = null,
                        format = media.format,
                        qualityLabel = qLabel,
                        estimatedSizeBytes = calculatedSize,
                        isAudio = true,
                        rawMedia = media,
                        directUrl = media.url,
                    )
                )
            } else if (media.format.uppercase(Locale.ROOT) in setOf("MP4", "WEBM", "MKV", "MOV", "AVI", "3GP", "MPEG", "FLV", "OGV", "WMV", "TS", "M2TS", "VOB", "M4V")) {
                val height = media.height.takeIf { it > 0 } ?: 0
                val width = media.width.takeIf { it > 0 } ?: 0
                val dimensionLabel = when {
                    width > 0 && height > 0 -> "${width}×${height}"
                    height > 0 -> "${height}p"
                    else -> null
                }
                val res = dimensionLabel ?: media.formatId?.takeIf { it.isNotBlank() } ?: "Original"
                val size = media.sizeBytes?.takeIf { it > 0L }
                val duration = media.durationSeconds?.takeIf { it > 0L }
                val measuredBitrate = if (size != null && duration != null && duration > 0L) (size * 8L) / duration else null
                val bitrateStr = measuredBitrate?.let { BrowserManifestParser.formatBitrate(it) }
                val qualityDescription = listOfNotNull(
                    bitrateStr,
                    dimensionLabel,
                    duration?.let(::formatHlsDuration),
                ).joinToString(" · ").ifBlank { "Original video stream · resolution unavailable" }
                val desc = if (media.hasVideo == true && media.hasAudio == false) {
                    "Video-only stream · audio track not included · $qualityDescription"
                } else qualityDescription
                val calculatedSize = size
                val qualityBadge = when {
                    height >= 2160 -> "4K"
                    height >= 1440 -> "2K"
                    height >= 1080 -> "HD"
                    height in 1..144 -> "Low"
                    else -> null
                }
                videoFormats.add(
                    SocialMediaFormat(
                        id = BrowserMediaCoordinator.detectedMediaIdentity(media),
                        category = "VIDEO",
                        title = when {
                            height >= 2160 -> "Ultra HD ($res)"
                            height >= 1440 -> "2K Quad HD ($res)"
                            height >= 720 -> "High quality ($res)"
                            height > 0 -> "Detected ($res)"
                            else -> if (media.hasVideo == true && media.hasAudio == false) "Original video (video-only)" else "Original video"
                        },
                        description = desc,
                        badge = qualityBadge,
                        format = media.format,
                        qualityLabel = res,
                        estimatedSizeBytes = calculatedSize,
                        isAudio = false,
                        rawMedia = media,
                        directUrl = media.url,
                    )
                )

            }
        }
    }

    // High to Low sorting
    videoFormats.sortWith(
        compareByDescending<SocialMediaFormat> { extractResolutionHeight(it.qualityLabel) }
            .thenByDescending { actualFormatBitrate(it) },
    )
    // Always remove sub-360p videos (below 360p, e.g. 144p, 240p) and non-standard/unwanted formats (like WebM)
    videoFormats.removeAll { format ->
        val h = format.rawMedia?.height?.takeIf { it > 0 }
            ?: format.dashOption?.height?.takeIf { it > 0 }
            ?: format.hlsVariant?.height?.takeIf { it > 0 }
            ?: extractResolutionHeight(format.qualityLabel)
        val isSub360p = h in 1..359
        val isWebmOrJunkFormat = format.format.equals("WEBM", ignoreCase = true) || format.format.equals("WEBP", ignoreCase = true)
        val isTinyJunk = (h == 0 && format.estimatedSizeBytes != null && format.estimatedSizeBytes < 500_000L)
        isSub360p || isWebmOrJunkFormat || isTinyJunk
    }

    if (videoFormats.isNotEmpty()) {
        // Show only requested AAC presets (>= 128 kbps) that the device reports it can encode.
        val audioSource = videoFormats.firstOrNull { format ->
            when {
                format.hlsVariant != null -> !format.hlsVariant.isAudioOnly &&
                    (format.rawMedia?.hasAudio != false || format.hlsAudioVariant != null) &&
                    (format.hlsVariant.audioGroupId.isNullOrBlank() ||
                        format.hlsAudioVariant?.groupId == format.hlsVariant.audioGroupId) &&
                    format.rawMedia?.isLive != true
                format.dashOption != null -> dashPrompt?.isLiveRecording != true &&
                    dashPrompt?.audioOptions?.isNotEmpty() == true
                else -> format.rawMedia?.hasAudio != false && format.rawMedia?.isLive != true
            }
        }
        musicFormats.clear()
        if (audioSource != null) {
            MediaAudioTranscoder.supportedBitratePresetsKbps().filter { it >= 128 }.forEach { bitrateKbps ->
                val durationSeconds = audioSource.rawMedia?.durationSeconds?.takeIf { it > 0L }
                    ?: audioSource.hlsVariant?.let { hlsPrompt?.durationSeconds?.takeIf { seconds -> seconds > 0L } }
                val estimatedAudioBytes = durationSeconds?.let { seconds ->
                    runCatching {
                        Math.addExact(Math.multiplyExact(seconds, bitrateKbps.toLong() * 1_000L) / 8L, 32L * 1024L)
                    }.getOrNull()
                }
                val qualityTag = when {
                    bitrateKbps >= 320 -> "Ultra HQ"
                    bitrateKbps >= 256 -> "High Quality"
                    bitrateKbps >= 192 -> "Enhanced"
                    else -> "Standard"
                }
                musicFormats += SocialMediaFormat(
                    id = "audio-export:${audioSource.id}:$bitrateKbps",
                    category = "AUDIO",
                    title = "M4A Audio · $bitrateKbps kbps ($qualityTag)",
                    description = "AAC high-fidelity audio auto-converted from video",
                    format = "M4A",
                    qualityLabel = "$bitrateKbps kbps",
                    estimatedSizeBytes = estimatedAudioBytes,
                    isAudio = true,
                    audioConversionSourceId = audioSource.id,
                    audioConversionBitrateKbps = bitrateKbps,
                )
            }
        }
    }
    musicFormats.removeAll { format ->
        val kbps = extractBitrateKbps(format.qualityLabel)
        kbps in 1..127
    }
    musicFormats.sortByDescending { extractBitrateKbps(it.qualityLabel) }

    val activePageMedia = activeTab?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.url, pageUrl) }?.detectedMedia.orEmpty()
    val resolvedThumbnail = thumbnailUrl?.takeIf(BrowserMediaCoordinator::isSafeHttpUrl)
        ?: safeMediaList.firstNotNullOfOrNull { it.thumbnailUrl?.takeIf(BrowserMediaCoordinator::isSafeHttpUrl) }
        ?: activePageMedia.firstNotNullOfOrNull { it.thumbnailUrl?.takeIf(BrowserMediaCoordinator::isSafeHttpUrl) }
        ?: _socialMediaDownloadPrompt.value?.thumbnailUrl?.takeIf(BrowserMediaCoordinator::isSafeHttpUrl)

    val displayTitle = cleanMediaDisplayTitle(title)
        .ifBlank { Uri.parse(pageUrl).host.orEmpty().ifBlank { "Media download" } }
    _socialMediaDownloadPrompt.value = SocialMediaDownloadPrompt(
        title = displayTitle,
        pageUrl = pageUrl,
        musicFormats = musicFormats.distinctBy { it.id },
        videoFormats = videoFormats.distinctBy { it.id },
        privateMode = activeTab?.privateMode ?: false,
        thumbnailUrl = resolvedThumbnail,
        sourceName = sourceName ?: _socialMediaDownloadPrompt.value?.sourceName,
        isResolving = isResolving,
        resolutionMessage = resolutionMessage,
    )

    safeMediaList.take(6).forEach { probeMedia ->
        if (probeMedia.sizeBytes == null || probeMedia.sizeBytes <= 0L) {
            probeMediaSizeAsync(
                pageUrl,
                probeMedia.url,
                activeTab?.privateMode ?: false,
                probeMedia.requestReferer,
            )
        }
    }
}

internal fun BrowserViewModel.coordinateProbeMediaSizeAsync(
    pageUrl: String,
    mediaUrl: String,
    privateMode: Boolean,
    requestReferer: String = "",
    requestHeadersJson: String = "",
) {
    if (!BrowserMediaCoordinator.isSafeHttpUrl(mediaUrl) || mediaUrl == pageUrl) return
    viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
        try {
            val referer = requestReferer.takeIf(BrowserMediaCoordinator::isSafeHttpReferer) ?: pageUrl
            val response = fetchGeckoResource(mediaUrl, privateMode, referer, "bytes=0-1", requestHeadersJson = requestHeadersJson)
            val totalBytes = try {
                if (response.statusCode !in 200..299) null else {
                    val contentRange = response.headers.entries
                        .firstOrNull { it.key.equals("content-range", true) }?.value.orEmpty()
                    contentRange.substringAfter("/", "").toLongOrNull()?.takeIf { it > 0L }
                        ?: if (response.statusCode == 200) {
                            response.headers.entries.firstOrNull { it.key.equals("content-length", true) }
                                ?.value?.toLongOrNull()?.takeIf { it > 0L }
                        } else null
                }
            } finally {
                response.body?.let { runCatching { it.close() } }
            }
                if (totalBytes != null && totalBytes > 0L) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        val currentPrompt = _socialMediaDownloadPrompt.value
                        if (currentPrompt != null && BrowserMediaCoordinator.sameMediaPage(currentPrompt.pageUrl, pageUrl)) {
                            _socialMediaDownloadPrompt.value = currentPrompt.copy(
                                videoFormats = currentPrompt.videoFormats.map { fmt ->
                                    if (fmt.rawMedia?.url == mediaUrl) fmt.copy(estimatedSizeBytes = totalBytes) else fmt
                                },
                                musicFormats = currentPrompt.musicFormats.map { fmt ->
                                    if (fmt.rawMedia?.url == mediaUrl) fmt.copy(estimatedSizeBytes = totalBytes) else fmt
                                },
                            )
                        }
                    }
                }
        } catch (_: Exception) {
            // Size remains unavailable when the server does not expose it.
        }
    }
}

internal fun BrowserViewModel.coordinateDismissSocialMediaDownloadPrompt() {
    if (_socialMediaDownloadPrompt.value?.isResolving == true) cancelMediaPreparation()
    _socialMediaDownloadPrompt.value = null
}

private fun formatHlsDuration(seconds: Long): String {
    val hours = seconds / 3_600L
    val minutes = (seconds % 3_600L) / 60L
    val remainingSeconds = seconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(Locale.ROOT, hours, minutes, remainingSeconds)
    } else {
        "%d:%02d".format(Locale.ROOT, minutes, remainingSeconds)
    }
}

internal fun BrowserViewModel.coordinateDownloadSocialMediaFormat(prompt: SocialMediaDownloadPrompt, format: SocialMediaFormat) {
    if (format.audioConversionBitrateKbps > 0) {
        val sourceFormat = prompt.videoFormats.firstOrNull { it.id == format.audioConversionSourceId }
        if (sourceFormat == null) {
            _downloadMessage.value = "The video audio source is no longer available. Reopen the download options and try again."
            return
        }
        when {
            sourceFormat.hlsVariant != null -> {
                val hlsPrompt = _hlsVariantPrompt.value
                    ?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.pageUrl, prompt.pageUrl) }
                if (hlsPrompt == null || sourceFormat.hlsVariant !in hlsPrompt.variants) {
                    _downloadMessage.value = "The HLS audio source expired. Tap the download icon again to reload it."
                    return
                }
                dismissSocialMediaDownloadPrompt()
                chooseHlsVariant(
                    hlsPrompt,
                    sourceFormat.hlsVariant,
                    sourceFormat.hlsAudioVariant,
                    format.audioConversionBitrateKbps,
                )
            }
            sourceFormat.dashOption != null -> {
                val dashPrompt = _dashQualityPrompt.value
                    ?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.pageUrl, prompt.pageUrl) }
                if (dashPrompt == null || sourceFormat.dashOption !in dashPrompt.videoOptions) {
                    _downloadMessage.value = "The DASH audio source expired. Tap the download icon again to reload it."
                    return
                }
                chooseDashQuality(
                    dashPrompt,
                    sourceFormat.dashOption,
                    dashPrompt.audioOptions.maxByOrNull { it.bandwidth },
                    format.audioConversionBitrateKbps,
                )
                dismissSocialMediaDownloadPrompt()
            }
            else -> {
                val audioFormat = sourceFormat.copy(
                    id = format.id,
                    category = "AUDIO",
                    title = format.title,
                    format = "M4A",
                    qualityLabel = format.qualityLabel,
                    isAudio = true,
                    audioConversionBitrateKbps = format.audioConversionBitrateKbps,
                )
                dismissSocialMediaDownloadPrompt()
                startDirectMediaDownloadTask(
                    fileName = "${prompt.title.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().take(90).ifBlank { "Media_Download" }}_Audio_${format.audioConversionBitrateKbps}kbps.m4a",
                    mimeType = "audio/mp4",
                    format = audioFormat,
                    prompt = prompt,
                )
            }
        }
        return
    }

    if (format.dashOption != null) {
        val dashPrompt = _dashQualityPrompt.value
        if (dashPrompt == null) {
            _downloadMessage.value = "Video qualities expired. Tap the download icon again to reload them."
            return
        }
        if (format.dashOption.isVideo) {
            chooseDashQuality(dashPrompt, format.dashOption, dashPrompt.audioOptions.firstOrNull())
        } else {
            chooseDashQuality(dashPrompt, null, format.dashOption)
        }
        return
    }
    if (format.hlsVariant != null) {
        val adaptiveReferer = _hlsVariantPrompt.value
            ?.takeIf { BrowserMediaCoordinator.sameMediaPage(it.pageUrl, prompt.pageUrl) }
            ?.requestReferer
            ?.takeIf(BrowserMediaCoordinator::isSafeHttpReferer)
            ?: prompt.pageUrl
        dismissSocialMediaDownloadPrompt()
        val hlsPrompt = HlsVariantPrompt(
            title = prompt.title,
            sourceUrl = format.hlsVariant.url,
            privateMode = prompt.privateMode,
            variants = listOf(format.hlsVariant),
            pageUrl = prompt.pageUrl,
            requestReferer = adaptiveReferer,
        )
        chooseHlsVariant(hlsPrompt, format.hlsVariant, format.hlsAudioVariant)
        return
    }

    val directUrl = format.directUrl ?: format.rawMedia?.url ?: prompt.pageUrl
    val media = format.rawMedia ?: DetectedMedia(
        url = directUrl,
        mimeType = "",
        format = format.format,
        title = prompt.title
    )
    dismissSocialMediaDownloadPrompt()

    if (format.rawMedia != null && format.rawMedia.url != prompt.pageUrl) {
        downloadDetectedMedia(format.rawMedia, prompt.privateMode)
        return
    }

    val safeTitle = prompt.title.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().take(90).ifBlank { "Media_Download" }
    val ext = format.format.lowercase(Locale.ROOT)
    val mime = media.mimeType.takeIf(String::isNotBlank) ?: "application/octet-stream"
    val fileName = "${safeTitle}_${format.qualityLabel}.$ext"

    startDirectMediaDownloadTask(
        fileName = fileName,
        mimeType = mime,
        format = format,
        prompt = prompt,
    )
}

internal fun BrowserViewModel.coordinateStartDirectMediaDownloadTask(
    fileName: String,
    mimeType: String,
    format: SocialMediaFormat,
    prompt: SocialMediaDownloadPrompt,
) {
    val source = format.directUrl ?: format.rawMedia?.url ?: prompt.pageUrl
    if (!BrowserMediaCoordinator.isSafeHttpUrl(source)) {
        _downloadMessage.value = "This item is not a directly downloadable media file."
        return
    }

    if (source == prompt.pageUrl) {
        if (format.audioConversionBitrateKbps > 0) {
            _downloadMessage.value = "This page hasn't exposed a direct video stream yet. Play the video and reopen the download options."
            resolveSharedMediaStreams(prompt.pageUrl, activeTabId.value)
            return
        }
        val fallbackMedia = activeTab?.detectedMedia?.firstOrNull { isDownloadableDirectMedia(it, prompt.pageUrl) }
        if (fallbackMedia != null) {
            downloadDetectedMedia(fallbackMedia, prompt.privateMode)
            return
        }
        _downloadMessage.value = "Video stream is loading. Play the video on the page and tap download again."
        resolveSharedMediaStreams(prompt.pageUrl, activeTabId.value)
        return
    }

    val downloadId = UUID.randomUUID().toString()
    val appContext = getApplication<Application>()
    val tempFile = File(appContext.filesDir, "downloads/$downloadId.part").apply { parentFile?.mkdirs() }
    val estimatedBytes = format.estimatedSizeBytes?.takeIf { it > 0L } ?: -1L

    val initialEntry = DownloadEntry(
        id = downloadId,
        fileName = fileName,
        mimeType = mimeType,
        uri = defaultDownloadDestination(mimeType, fileName),
        storageLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Downloads/Espium/${DownloadFileManager.espiumDownloadFolder(mimeType, fileName)}" else "App storage/Download/Espium/${DownloadFileManager.espiumDownloadFolder(mimeType, fileName)}",
        sourceUrl = format.directUrl ?: format.rawMedia?.url ?: prompt.pageUrl,
        sizeBytes = 0L,
        downloadedAt = System.currentTimeMillis(),
        status = DownloadStatus.QUEUED,
        totalBytes = estimatedBytes,
        temporaryPath = tempFile.absolutePath,
        privateMode = prompt.privateMode,
        requestReferer = format.rawMedia?.requestReferer
            ?.takeIf(BrowserMediaCoordinator::isSafeHttpReferer)
            ?: prompt.pageUrl,
        audioConversionBitrateKbps = format.audioConversionBitrateKbps,
    )

    // Show the Downloads tab immediately; the job inserts the task before any later update.
    requestOpenDownloads(if (format.isAudio) "audio" else "video")

    val job = DownloadRuntime.scope.launch(start = CoroutineStart.LAZY) {
        var taskCreatedInMediaStore = false
        var targetUri: Uri? = null
        val resolver = appContext.contentResolver

        try {
            DownloadRuntime.recoverOnce { repository.recoverInterruptedDownloads() }
            repository.upsertDownloadTask(initialEntry)
            val streamUrl = format.directUrl ?: format.rawMedia?.url
            ?: throw IllegalStateException("This item no longer has a direct media URL.")
            if (streamUrl == prompt.pageUrl || !streamUrl.startsWith("http", ignoreCase = true)) {
                throw IllegalStateException("This item is a webpage, not a downloadable media file.")
            }

            // Create destination file
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Espium/${DownloadFileManager.espiumDownloadFolder(mimeType, fileName)}")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                targetUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Could not create file in Downloads/Espium.")
                taskCreatedInMediaStore = true
            } else {
                val directory = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IllegalStateException("Device storage is unavailable.")
                val targetDir = File(directory, "Espium/${DownloadFileManager.espiumDownloadFolder(mimeType, fileName)}").apply { mkdirs() }
                val file = File(targetDir, fileName)
                targetUri = Uri.fromFile(file)
            }

            val target = targetUri ?: throw IllegalStateException("No target file location created.")
            val runningTask = initialEntry.copy(
                sourceUrl = streamUrl,
                uri = target.toString(),
                status = DownloadStatus.DOWNLOADING,
            )
            repository.upsertDownloadTask(runningTask)
            DownloadForegroundService.start(appContext, downloadId, fileName)

            executeStreamDownload(runningTask, taskCreatedInMediaStore)

        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (taskCreatedInMediaStore && targetUri != null) {
                runCatching { resolver.delete(targetUri, null, null) }
            }
            val failedEntry = (repository.getDownloadTask(downloadId) ?: initialEntry).copy(
                status = DownloadStatus.FAILED,
                errorMessage = error.message ?: "Download failed",
            )
            repository.upsertDownloadTask(failedEntry)
            _downloadMessage.value = "Download failed: ${error.message ?: "could not save file"}"
        } finally {
            DownloadForegroundService.stop(appContext, downloadId, fileName, targetUri?.toString(), mimeType)
            currentCoroutineContext()[Job]?.let { downloadJobs.remove(downloadId, it) }
        }
    }

    downloadJobs[downloadId] = job
    job.start()
}

internal suspend fun BrowserViewModel.coordinateExecuteStreamDownload(
    task: DownloadEntry,
    isPendingMediaStore: Boolean,
) {
    val response = fetchGeckoResource(task.sourceUrl, task.privateMode, task.requestReferer, requestHeadersJson = task.requestHeadersJson)
    val body = response.body ?: throw java.io.IOException("Media response had no file data")
    val headers = response.headers.entries
    fun header(name: String): String = headers.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value.orEmpty()

    if (response.statusCode !in 200..299 || response.statusCode == 206) {
        body.close()
        throw java.io.IOException("Media source returned HTTP ${response.statusCode}")
    }
    val contentType = header("content-type").substringBefore(';').trim()
    if (contentType.equals("text/html", true) || contentType.equals("text/plain", true)) {
        body.close()
        throw java.io.IOException("Media source returned a webpage instead of a media file")
    }
    val contentLength = header("content-length").toLongOrNull()?.takeIf { it > 0L } ?: -1L
    val taskWithHeaders = task.copy(
        totalBytes = contentLength,
        supportsResume = header("accept-ranges").contains("bytes", ignoreCase = true),
        etag = header("etag"),
        lastModified = header("last-modified"),
        useGeckoForResume = true,
    )
    repository.upsertDownloadTask(taskWithHeaders)
    registerDownloadBody(task.id, body)
    try {
        transferDownload(taskWithHeaders, body, isPendingMediaStore)
    } finally {
        runCatching { body.close() }
        unregisterDownloadBody(task.id, body)
    }
}
