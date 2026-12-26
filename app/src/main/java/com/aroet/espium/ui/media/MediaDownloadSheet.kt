package com.aroet.espium.ui.media

import android.app.Activity
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.aroet.espium.browser.SocialMediaFormat
import com.aroet.espium.browser.SocialMediaDownloadPrompt
import coil.compose.AsyncImage
import com.aroet.espium.browser.DetectedMedia
import com.aroet.espium.browser.DashQualityOption
import com.aroet.espium.browser.WebsiteVideoDownloadPrompt
import com.aroet.espium.R
import java.util.Locale
import coil.request.ImageRequest
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.aroet.espium.ui.downloads.formatDownloadSize

private var cachedRewardedAd: java.lang.ref.WeakReference<RewardedAd>? = null
private var isPreloadingAd = false

private fun preloadRewardedAd(context: android.content.Context) {
    val appContext = context.applicationContext
    if (cachedRewardedAd?.get() != null || isPreloadingAd) return
    isPreloadingAd = true
    val adUnitId = appContext.getString(R.string.admob_rewarded_ad_unit_id)
    val adRequest = AdRequest.Builder().build()
    RewardedAd.load(
        appContext,
        adUnitId,
        adRequest,
        object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                cachedRewardedAd = java.lang.ref.WeakReference(ad)
                isPreloadingAd = false
            }
            override fun onAdFailedToLoad(error: LoadAdError) {
                cachedRewardedAd = null
                isPreloadingAd = false
            }
        }
    )
}

internal object RewardedAdSessionManager {
    private var downloadClickCount = 0
    private var sessionAdsShownCount = 0

    @Synchronized
    fun onDownloadClicked(): Boolean {
        downloadClickCount++
        if (sessionAdsShownCount >= 4) {
            return false
        }
        val isThird = (downloadClickCount % 3 == 0)
        if (isThird) {
            sessionAdsShownCount++
            return true
        }
        return false
    }

    @Synchronized
    fun resetSession() {
        downloadClickCount = 0
        sessionAdsShownCount = 0
    }
}

internal fun showRewardedAd(context: android.content.Context, onAdDismissed: () -> Unit) {
    val activity = context as? android.app.Activity
    if (activity == null || activity.isFinishing || activity.isDestroyed) {
        onAdDismissed()
        return
    }

    var hasTriggered = false
    fun triggerOnce() {
        if (!hasTriggered) {
            hasTriggered = true
            onAdDismissed()
        }
    }

    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    val timeoutRunnable = Runnable { triggerOnce() }
    handler.postDelayed(timeoutRunnable, 2800L)

    val preloaded = cachedRewardedAd?.get()
    if (preloaded != null) {
        cachedRewardedAd = null
        preloaded.fullScreenContentCallback = object : com.google.android.gms.ads.FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                handler.removeCallbacks(timeoutRunnable)
                preloaded.fullScreenContentCallback = null
                preloadRewardedAd(context)
                triggerOnce()
            }
            override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) {
                handler.removeCallbacks(timeoutRunnable)
                preloaded.fullScreenContentCallback = null
                preloadRewardedAd(context)
                triggerOnce()
            }
        }
        preloaded.show(activity) { _ -> }
        return
    }

    val adUnitId = context.getString(R.string.admob_rewarded_ad_unit_id)
    val adRequest = AdRequest.Builder().build()
    RewardedAd.load(
        activity.applicationContext,
        adUnitId,
        adRequest,
        object : RewardedAdLoadCallback() {
            override fun onAdLoaded(ad: RewardedAd) {
                handler.removeCallbacks(timeoutRunnable)
                if (activity.isFinishing || activity.isDestroyed) {
                    triggerOnce()
                    return
                }
                ad.fullScreenContentCallback = object : com.google.android.gms.ads.FullScreenContentCallback() {
                    override fun onAdDismissedFullScreenContent() {
                        handler.removeCallbacks(timeoutRunnable)
                        ad.fullScreenContentCallback = null
                        preloadRewardedAd(context)
                        triggerOnce()
                    }
                    override fun onAdFailedToShowFullScreenContent(error: com.google.android.gms.ads.AdError) {
                        handler.removeCallbacks(timeoutRunnable)
                        ad.fullScreenContentCallback = null
                        preloadRewardedAd(context)
                        triggerOnce()
                    }
                }
                ad.show(activity) { _ -> }
            }
            override fun onAdFailedToLoad(error: LoadAdError) {
                handler.removeCallbacks(timeoutRunnable)
                triggerOnce()
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebsiteVideoDownloadBottomSheet(
    prompt: WebsiteVideoDownloadPrompt,
    onDownloadMedia: (DetectedMedia) -> Unit,
    onDownloadHls: (com.aroet.espium.browser.HlsVariant) -> Unit,
    onDownloadDash: (DashQualityOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val thumbnailCandidates = remember(prompt) {
        listOfNotNull(
            prompt.thumbnailUrl,
            prompt.mediaItems.firstNotNullOfOrNull { it.thumbnailUrl?.takeIf(String::isNotBlank) },
            prompt.hlsPrompt?.thumbnailUrl,
            prompt.dashPrompt?.thumbnailUrl,
        ).filter(String::isNotBlank).distinct()
    }
    val mediaItems = remember(prompt) {
        prompt.mediaItems.distinctBy { it.url }.sortedWith(
            compareByDescending<DetectedMedia> { it.height }.thenBy { it.format }
        )
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 14.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close video downloads")
                }
                DownloadThumbnailPreview(
                    urls = thumbnailCandidates,
                    referer = prompt.pageUrl,
                    contentDescription = prompt.title,
                    modifier = Modifier.size(56.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Download video", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(prompt.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (prompt.isLoading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .height(2.5.dp)
                        .clip(RoundedCornerShape(1.25.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
            Text(
                when {
                    prompt.isLoading -> "Loading video qualities…"
                    prompt.hlsPrompt != null -> "Choose a quality. Espium checks the playlist and offers a download or live recording when supported."
                    prompt.dashPrompt != null -> "Choose an available video quality or an audio-only track."
                    else -> "Choose a media file detected from this video."
                },
                Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            mediaItems.forEach { media ->
                val quality = when {
                    media.width > 0 && media.height > media.width -> "${media.width}×${media.height}"
                    media.height > 0 -> "${media.height}p"
                    else -> media.format.uppercase(Locale.ROOT)
                }
                val codecInfo = listOfNotNull(media.videoCodec, media.audioCodec).joinToString(", ").takeIf { it.isNotBlank() }
                val titleLabel = listOfNotNull("${media.format.uppercase(Locale.ROOT)} · $quality", codecInfo).joinToString(" · ")
                WebsiteDownloadOptionRow(
                    title = titleLabel,
                    subtitle = media.sizeBytes?.let(::formatDownloadSize) ?: "Size Unavailable",
                    onClick = { onDownloadMedia(media) },
                )
            }
            prompt.hlsPrompt?.variants.orEmpty().forEach { variant ->
                val mainTitle = if (variant.isAudioOnly) variant.label else variant.label.substringBefore(" ·").ifBlank { "${variant.height}p" }
                WebsiteDownloadOptionRow(
                    title = if (variant.isAudioOnly) mainTitle else "HLS · $mainTitle",
                    subtitle = variant.estimatedSizeBytes?.let { "~${formatDownloadSize(it)} (Est)" }
                        ?: if (variant.isAudioOnly) "HLS audio · Size unavailable" else "Size unavailable",
                    onClick = { onDownloadHls(variant) },
                )
            }
            prompt.dashPrompt?.videoOptions.orEmpty().forEach { option ->
                val codecsInfo = option.codecs.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                WebsiteDownloadOptionRow(
                    title = "MP4 · ${option.label.substringBefore(" ·").ifBlank { "Quality unavailable" }}$codecsInfo",
                    subtitle = option.estimatedSizeBytes?.let { "~${formatDownloadSize(it)} (Est)" } ?: "Size unavailable",
                    onClick = { onDownloadDash(option) },
                )
            }
            prompt.dashPrompt?.audioOptions.orEmpty().forEach { option ->
                val langInfo = option.language.takeIf { it.isNotBlank() }?.let { " [$it]" }.orEmpty()
                WebsiteDownloadOptionRow(
                    title = "Audio only · ${option.label.substringBefore(" ·").ifBlank { "Audio" }}$langInfo",
                    subtitle = option.estimatedSizeBytes?.let { "~${formatDownloadSize(it)} (Est)" } ?: "DASH Audio (Size Unavailable)",
                    onClick = { onDownloadDash(option) },
                )
            }
        }
    }
}

@Composable
private fun WebsiteDownloadOptionRow(title: String, subtitle: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.FileDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = "Download $title", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun UniversalMediaDownloadBottomSheet(
    prompt: SocialMediaDownloadPrompt,
    isResolvingStreams: Boolean = false,
    onWatchAdAndDownload: (SocialMediaFormat) -> Unit,
    onDirectDownload: (SocialMediaFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        preloadRewardedAd(context)
    }

    val downloadPrefs = remember(context) { context.getSharedPreferences("browser_download_settings", android.content.Context.MODE_PRIVATE) }
    val prefAudio = remember { downloadPrefs.getString("preferred_audio_quality", "Original") ?: "Original" }
    val prefVideo = remember { downloadPrefs.getString("preferred_video_quality", "Original") ?: "Original" }

    var isExpanded by remember(prompt) { mutableStateOf(true) }
    val defaultFormat = remember(prompt, prefAudio, prefVideo) {
        prompt.videoFormats.firstOrNull { it.qualityLabel.equals(prefVideo, true) }
            ?: prompt.videoFormats.firstOrNull { it.qualityLabel.equals("Original", true) }
            ?: prompt.videoFormats.firstOrNull()
            ?: prompt.musicFormats.firstOrNull { it.qualityLabel.equals(prefAudio, true) }
            ?: prompt.musicFormats.firstOrNull { it.qualityLabel.equals("Original", true) }
            ?: prompt.musicFormats.firstOrNull()
    }
    var selectedFormat by remember(prompt) { mutableStateOf<SocialMediaFormat?>(defaultFormat) }

    val accentColor = MaterialTheme.colorScheme.primary

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(top = 14.dp, bottom = 24.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close download options")
                }
                Text(
                    "Download options",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }

            Spacer(Modifier.height(10.dp))

            val hostName = remember(prompt.pageUrl) {
                runCatching { Uri.parse(prompt.pageUrl).host.orEmpty().removePrefix("www.") }.getOrDefault("Media")
            }
            val sourceText = remember(prompt.sourceName, hostName) {
                val src = prompt.sourceName?.takeIf { it.isNotBlank() } ?: hostName
                if (src.startsWith("Source:", ignoreCase = true)) src else "Source: $src"
            }
            val thumbnailCandidates = remember(prompt) {
                listOfNotNull(
                    prompt.thumbnailUrl,
                    prompt.videoFormats.firstNotNullOfOrNull { it.rawMedia?.thumbnailUrl?.takeIf(String::isNotBlank) },
                    prompt.musicFormats.firstNotNullOfOrNull { it.rawMedia?.thumbnailUrl?.takeIf(String::isNotBlank) },
                ).filter(String::isNotBlank).distinct()
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DownloadThumbnailPreview(
                        urls = thumbnailCandidates,
                        referer = prompt.pageUrl,
                        contentDescription = prompt.title,
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = prompt.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = sourceText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "Choose a video quality or an audio track",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )

            if (prompt.isResolving || isResolvingStreams) {
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .clip(RoundedCornerShape(1.25.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                Spacer(Modifier.height(6.dp))
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (isExpanded) {
                    if (prompt.musicFormats.isNotEmpty()) {
                        Text(
                            "Audio",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        )
                        prompt.musicFormats.forEach { format ->
                            SocialMediaFormatItemRow(
                                format = format,
                                isSelected = selectedFormat?.id == format.id,
                                onSelect = {
                                    selectedFormat = format
                                    downloadPrefs.edit().putString("preferred_audio_quality", format.qualityLabel).apply()
                                },
                                accentColor = accentColor,
                            )
                        }
                    }

                    if (prompt.videoFormats.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Video",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        )
                        prompt.videoFormats.forEach { format ->
                            SocialMediaFormatItemRow(
                                format = format,
                                isSelected = selectedFormat?.id == format.id,
                                onSelect = {
                                    selectedFormat = format
                                    downloadPrefs.edit().putString("preferred_video_quality", format.qualityLabel).apply()
                                },
                                accentColor = accentColor,
                            )
                        }
                    }

                    if (prompt.musicFormats.size > 1 || prompt.videoFormats.size > 2) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { isExpanded = false }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Show fewer",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(Icons.Default.ExpandLess, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    val shortMusic = prompt.musicFormats.take(1)
                    val shortVideo = prompt.videoFormats.take(2)

                    if (shortMusic.isNotEmpty()) {
                        Text(
                            "Audio",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        )
                        shortMusic.forEach { format ->
                            SocialMediaFormatItemRow(
                                format = format,
                                isSelected = selectedFormat?.id == format.id,
                                onSelect = {
                                    selectedFormat = format
                                    downloadPrefs.edit().putString("preferred_audio_quality", format.qualityLabel).apply()
                                },
                                accentColor = accentColor,
                            )
                        }
                    }

                    if (shortVideo.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Video",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                        )
                        shortVideo.forEach { format ->
                            SocialMediaFormatItemRow(
                                format = format,
                                isSelected = selectedFormat?.id == format.id,
                                onSelect = {
                                    selectedFormat = format
                                    downloadPrefs.edit().putString("preferred_video_quality", format.qualityLabel).apply()
                                },
                                accentColor = accentColor,
                            )
                        }
                    }

                    if (prompt.musicFormats.size > 1 || prompt.videoFormats.size > 2) {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { isExpanded = true }
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "More formats",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "All",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Icon(
                                    Icons.Default.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                if (prompt.musicFormats.isEmpty() && prompt.videoFormats.isEmpty()) {
                    Text(
                        prompt.resolutionMessage ?: if (prompt.isResolving || isResolvingStreams) "Loading video qualities…" else "No direct media file is available yet. Play the video or use the website's download option if available.",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Button(
                onClick = {
                    val fmt = selectedFormat ?: return@Button
                    val isAdTurn = RewardedAdSessionManager.onDownloadClicked()
                    if (isAdTurn) {
                        onWatchAdAndDownload(fmt)
                    } else {
                        onDirectDownload(fmt)
                    }
                },
                enabled = selectedFormat != null && !prompt.isResolving && !isResolvingStreams,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                val selectedSize = selectedFormat?.let(::formatSocialMediaSize)
                val buttonLabel = when {
                    selectedSize != null -> "Download · $selectedSize"
                    else -> "Download"
                }
                Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(buttonLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun DownloadThumbnailPreview(
    urls: List<String>,
    referer: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var thumbnailIndex by remember(urls) { mutableIntStateOf(0) }
    var allThumbnailsFailed by remember(urls) { mutableStateOf(false) }
    val url = urls.getOrNull(thumbnailIndex)
    val request = remember(url, referer, context) {
        url?.let {
            ImageRequest.Builder(context)
                .data(it)
                .crossfade(true)
                .apply { if (referer.isNotBlank()) addHeader("Referer", referer) }
                .build()
        }
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (request != null && !allThumbnailsFailed) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onError = {
                    if (thumbnailIndex < urls.lastIndex) thumbnailIndex++
                    else allThumbnailsFailed = true
                },
            )
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.PlayCircle,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp),
                )
            }
        } else {
            Icon(
                Icons.Default.PlayCircle,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun SocialMediaFormatItemRow(
    format: SocialMediaFormat,
    isSelected: Boolean,
    onSelect: () -> Unit,
    accentColor: Color,
) {
    val height = format.resolutionHeightForDisplay()
    val videoFormatLabel = when {
        format.isAudio -> null
        format.hlsVariant != null -> format.qualityLabel
            .takeIf { it.isNotBlank() && !it.equals("Source playlist", true) }
            ?: "Original quality"
        format.dashOption != null -> "MP4"
        else -> format.format.trim().uppercase(Locale.ROOT).takeIf(String::isNotBlank)
    }
    val displayTitle = when {
        format.isAudio && format.hlsVariant?.isAudioOnly == true -> format.title.replaceFirst("Audio only", "Audio")
        format.isAudio && format.dashOption?.isVideo == false -> format.title.replaceFirst("Audio only", "Audio")
        format.isAudio -> format.title
        else -> videoFormatLabel ?: format.title
    }
    val qualityBadge = when {
        format.isAudio -> null
        height >= 2160 -> "4K Ultra HD"
        height >= 1440 -> "2K Quad HD"
        height >= 1080 -> "1080p Full HD"
        height >= 720  -> "720p HD"
        height >= 480  -> "480p SD"
        height >= 360  -> "360p"
        else -> format.badge
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (isSelected) accentColor.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (format.isAudio) Icons.Default.MusicNote else Icons.Default.PlayCircleOutline,
            contentDescription = null,
            tint = if (isSelected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    displayTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp),
                )
                qualityBadge?.let { badgeText ->
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = when {
                            height >= 1080 -> MaterialTheme.colorScheme.primaryContainer
                            height >= 720 -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.surfaceVariant
                        },
                    ) {
                        Text(
                            badgeText,
                            Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = when {
                                height >= 1080 -> MaterialTheme.colorScheme.onPrimaryContainer
                                height >= 720 -> MaterialTheme.colorScheme.onSecondaryContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
            format.description?.let { desc ->
                Text(
                    desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        val sizeText = formatSocialMediaSize(format) ?: "Size unavailable"
        Text(
            sizeText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.widthIn(max = 88.dp).padding(horizontal = 6.dp),
        )
        RadioButton(
            selected = isSelected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = accentColor,
            ),
        )
    }
}

private fun SocialMediaFormat.resolutionHeightForDisplay(): Int =
    rawMedia?.height?.takeIf { it > 0 }
        ?: dashOption?.height?.takeIf { it > 0 }
        ?: hlsVariant?.height?.takeIf { it > 0 }
        ?: Regex("(?:^|\\D)(\\d{3,4})p?", RegexOption.IGNORE_CASE)
            .find(qualityLabel)?.groupValues?.getOrNull(1)?.toIntOrNull()
        ?: 0

private fun formatSocialMediaSize(format: SocialMediaFormat): String? {
    val bytes = format.estimatedSizeBytes?.takeIf { it > 0L } ?: return null
    val isEstimate = format.hlsVariant != null || format.dashOption != null || format.audioConversionBitrateKbps > 0
    return (if (isEstimate) "~" else "") + formatDownloadSize(bytes)
}


