package com.aroet.espium.browser

import android.content.IntentSender
import android.graphics.Bitmap
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebResponse

data class SitePermissionPrompt(
    val id: String,
    val site: String,
    val permissionLabel: String,
    val privateMode: Boolean,
)

data class DownloadDeleteApprovalRequest(
    val requestId: Long,
    val intentSender: IntentSender,
)


data class AndroidPermissionPrompt(
    val id: String,
    val site: String,
    val permissions: List<String>,
    val permissionLabels: String,
    val tabId: Long,
    val privateMode: Boolean,
)

data class RuntimePermissionLaunch(val id: String, val permissions: List<String>)

data class MediaPermissionPrompt(
    val id: String,
    val site: String,
    val permissionLabels: String,
)

data class TranslationOffer(
    val tabId: Long,
    val pageUrl: String,
    val pageTitle: String,
    val fromLanguage: String,
    val toLanguage: String,
)

data class BrowserAutofillChoice(val id: String, val title: String, val subtitle: String)
data class BrowserAutofillPrompt(val id: String, val tabId: Long, val domain: String, val paymentCard: Boolean, val choices: List<BrowserAutofillChoice>)
data class BrowserFilePrompt(val id: String, val title: String, val multiple: Boolean, val folder: Boolean, val mimeTypes: List<String>)


data class BrowserPrivacyStats(
    val trackersBlocked: Int = 0,
    val adsBlocked: Int = 0,
    val cookiesBlocked: Int = 0,
    val fingerprintersBlocked: Int = 0,
)

data class PendingBrowserDownload(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val sourceUrl: String,
    val response: WebResponse,
    val privateMode: Boolean = false,
    val requestReferer: String = "",
)

data class DetectedMedia(
    val url: String,
    val mimeType: String,
    val format: String,
    val title: String,
    val width: Int = 0,
    val height: Int = 0,
    val videoId: String = "",
    val sizeBytes: Long? = null,
    val thumbnailUrl: String? = null,
    val author: String? = null,
    val durationSeconds: Long? = null,
    val kind: String = "",
    val streamType: String = "",
    val formatId: String? = null,
    val representationId: String? = null,
    val itag: Int? = null,
    val bitrate: Long? = null,
    val fps: Int? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val codecString: String? = null,
    val hasAudio: Boolean? = null,
    val hasVideo: Boolean? = null,
    val audioGroupId: String? = null,
    val videoGroupId: String? = null,
    val pairingGroupId: String? = null,
    val audioQuality: String? = null,
    val language: String? = null,
    val audioTrackId: String? = null,
    val isAdaptive: Boolean? = null,
    val isLive: Boolean? = null,
    val requestReferer: String = "",
    val requestHeadersJson: String = "",
)

data class DetectedMediaSelection(
    val items: List<DetectedMedia>,
    val privateMode: Boolean,
    val targetVideoId: String = "",
    val tabId: Long = 0L,
)

data class HlsVariant(
    val url: String,
    val label: String,
    val bandwidth: Long,
    val audioGroupId: String? = null,
    val height: Int = 0,
    val estimatedSizeBytes: Long? = null,
    val isAudioOnly: Boolean = false,
    val width: Int = 0,
)

data class HlsAudioVariant(
    val url: String,
    val groupId: String,
    val label: String,
    val isDefault: Boolean,
    val bandwidth: Long = 0L,
    val estimatedSizeBytes: Long? = null,
)

data class DashQualityOption(
    val id: String,
    val label: String,
    val bandwidth: Long,
    val estimatedSizeBytes: Long? = null,
    val height: Int = 0,
    val mimeType: String = "",
    val codecs: String = "",
    val language: String = "",
    val channelCount: Int = 0,
    val isVideo: Boolean = false,
)

data class DashQualityPrompt(
    val title: String,
    val sourceUrl: String,
    val privateMode: Boolean,
    val videoOptions: List<DashQualityOption>,
    val audioOptions: List<DashQualityOption>,
    val pageUrl: String = sourceUrl,
    val isLiveRecording: Boolean = false,
    val periodCount: Int = 1,
    val requestReferer: String = pageUrl,
    val requestHeadersJson: String = "",
    val thumbnailUrl: String? = null,
    val audioConversionBitrateKbps: Int = 0,
)

data class PendingDashDownload(
    val id: String,
    val fileName: String,
    val privateMode: Boolean,
    val plan: String,
    val estimatedSizeBytes: Long? = null,
    val isLiveRecording: Boolean = false,
    val periodCount: Int = 1,
    val audioOnly: Boolean = false,
    val requestReferer: String = "",
    val requestHeadersJson: String = "",
    val audioConversionBitrateKbps: Int = 0,
)

data class HlsVariantPrompt(
    val title: String,
    val sourceUrl: String,
    val privateMode: Boolean,
    val variants: List<HlsVariant>,
    val audioVariants: List<HlsAudioVariant> = emptyList(),
    val pageUrl: String = sourceUrl,
    val requestReferer: String = pageUrl,
    val requestHeadersJson: String = "",
    val durationSeconds: Long? = null,
    val thumbnailUrl: String? = null,
    val audioConversionBitrateKbps: Int = 0,
)

data class PendingHlsDownload(
    val id: String,
    val fileName: String,
    val mimeType: String,
    val sourceUrl: String,
    val privateMode: Boolean,
    val audioSourceUrl: String? = null,
    val pageUrl: String = sourceUrl,
    val estimatedSizeBytes: Long? = null,
    val isLiveRecording: Boolean = false,
    val audioOnly: Boolean = false,
    val requestReferer: String = pageUrl,
    val requestHeadersJson: String = "",
    val audioConversionBitrateKbps: Int = 0,
)

data class SocialMediaFormat(
    val id: String,
    val category: String,
    val title: String,
    val description: String? = null,
    val badge: String? = null,
    val format: String,
    val qualityLabel: String,
    val estimatedSizeBytes: Long? = null,
    val isAudio: Boolean = false,
    val rawMedia: DetectedMedia? = null,
    val hlsVariant: HlsVariant? = null,
    val hlsAudioVariant: HlsAudioVariant? = null,
    val dashOption: DashQualityOption? = null,
    val directUrl: String? = null,
    val audioConversionSourceId: String? = null,
    val audioConversionBitrateKbps: Int = 0,
)

data class OpenDownloadsRequest(
    val id: Long,
    val category: String? = null,
)

data class SocialMediaDownloadPrompt(
    val title: String,
    val pageUrl: String,
    val musicFormats: List<SocialMediaFormat>,
    val videoFormats: List<SocialMediaFormat>,
    val privateMode: Boolean = false,
    val playlistTitle: String? = null,
    val playlistItems: List<String> = emptyList(),
    val thumbnailUrl: String? = null,
    val sourceName: String? = null,
    val isResolving: Boolean = false,
    val resolutionMessage: String? = null,
)

data class WebsiteVideoDownloadPrompt(
    val title: String,
    val pageUrl: String,
    val mediaItems: List<DetectedMedia>,
    val privateMode: Boolean = false,
    val hlsPrompt: HlsVariantPrompt? = null,
    val dashPrompt: DashQualityPrompt? = null,
    val isLoading: Boolean = false,
    val thumbnailUrl: String? = null,
)

private val videoPlayerTitlePrefix = Regex("^\\s*video\\s+player\\s*[:：]\\s*", RegexOption.IGNORE_CASE)

internal fun cleanMediaDisplayTitle(title: String): String =
    title.replaceFirst(videoPlayerTitlePrefix, "").trim()

data class ActivePlayerMedia(
    val url: String,
    val title: String,
)

data class BrowserTab(
    val id: Long,
    val session: GeckoSession,
    val privateMode: Boolean,
    val desktopMode: Boolean = false,
    val url: String = "",
    val title: String = "New tab",
    val loading: Boolean = false,
    val progress: Int = 0,
    val pageLoadGeneration: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val errorMessage: String? = null,
    val securityVerified: Boolean = false,
    val securityException: Boolean = false,
    val detectedMedia: List<DetectedMedia> = emptyList(),
    val previewBitmap: Bitmap? = null,
    val lastViewedAt: Long = System.currentTimeMillis(),
    val groupName: String? = null,
)

internal data class ResourceRangeState(
    val requestHeader: String?,
    val absoluteStart: Long,
    val existingBytes: Long,
    val append: Boolean,
    val remainingBytes: Long?,
)
