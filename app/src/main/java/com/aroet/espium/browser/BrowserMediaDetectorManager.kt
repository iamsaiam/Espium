@file:Suppress("DEPRECATION", "OPT_IN_USAGE", "OPT_IN_USAGE_ERROR", "OPT_IN_IS_NOT_ENABLED")

package com.aroet.espium.browser

import android.net.Uri
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import java.util.Locale

/** Owns Gecko's media-detector extension, install queue, and native message bridge. */
internal class BrowserMediaDetectorManager(private val viewModel: BrowserViewModel) : WebExtension.MessageDelegate {
    private var mediaDetectorExtension: WebExtension? = null
    private var mediaDetectorInstallStarted = false
    private val pendingMediaLoads = mutableListOf<Pair<GeckoSession, String>>()

    override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
        val session = sender.session ?: return null
        val payload = message as? org.json.JSONObject ?: return null
        val messageType = payload.optString("type")
        if (messageType == "espium-youtube-filter-settings") {
            val pageUrl = viewModel._tabs.value.firstOrNull { it.session === session }?.url.orEmpty()
            if (!viewModel.isYouTubeUrl(pageUrl)) return null
            return GeckoResult.fromValue(org.json.JSONObject().apply {
                put("shorts", viewModel.mediaSettingsPreferences.getBoolean("youtube_block_shorts", false))
                put("playables", viewModel.mediaSettingsPreferences.getBoolean("youtube_block_playables", false))
                put("recommended", viewModel.mediaSettingsPreferences.getBoolean("youtube_block_recommended", false))
                put("distractions", viewModel.mediaSettingsPreferences.getBoolean("youtube_block_distractions", false))
                put("thumbnails", viewModel.mediaSettingsPreferences.getBoolean("youtube_block_thumbnails", false))
                put("dubbed", viewModel.mediaSettingsPreferences.getBoolean("youtube_block_dubbed", false))
                put("membersOnly", viewModel.mediaSettingsPreferences.getBoolean("youtube_block_members_only", false))
            })
        }
        if (messageType != "espium-media" && messageType != "espium-media-open") return null
        val currentTab = viewModel._tabs.value.firstOrNull { it.session === session } ?: return null
        val messagePageUrl = payload.optString("pageUrl").ifBlank { currentTab.url }
        if (viewModel.isYouTubeUrl(currentTab.url) || viewModel.isYouTubeUrl(messagePageUrl) ||
            currentTab.url.contains("google.com/search", true) || currentTab.url.contains("bing.com/search", true) ||
            messagePageUrl.contains("google.com/search", true) || messagePageUrl.contains("bing.com/search", true)) return null
        val isUserInitiatedOpen = messageType == "espium-media-open"
        // A media element can live in a cross-origin player iframe (e.g. streamserver.net inside moviesite.com).
        // Since sender.session matches currentTab, detections from any frame in this tab are valid for currentTab.
        if (isUserInitiatedOpen && currentTab.id != viewModel._activeTabId.value) return null
        if (messageType == "espium-media-open" && payload.optInt("frameId", 0) != 0) return null
        val items = payload.optJSONArray("items") ?: return null
        val detected = buildList {
            for (index in 0 until minOf(items.length(), BrowserViewModel.MAX_DETECTED_MEDIA)) {
                val item = items.optJSONObject(index) ?: continue
                val uri = item.optString("url")
                val title = item.optString("title")
                val author = item.optString("author").takeIf { it.isNotBlank() && it != "null" }
                if (uri.length > 8192 || viewModel.isYouTubeUrl(uri) || title.contains("youtube", true) ||
                    author?.contains("youtube", true) == true || item.optString("kind") == "segment" ||
                    BrowserViewModel.isMediaFragmentUrl(uri)) continue
                val scheme = runCatching { Uri.parse(uri).scheme?.lowercase() }.getOrNull()
                if (scheme != "http" && scheme != "https") continue
                val mime = item.optString("mime").ifBlank { item.optString("mimeType") }.lowercase()
                val reportedFormat = item.optString("format").uppercase(Locale.ROOT)
                val format = BrowserViewModel.mediaFormat(uri, mime)
                    ?: reportedFormat.takeIf { it in BrowserViewModel.DIRECT_MEDIA_FORMATS || it in setOf("HLS", "DASH") }
                    ?: continue
                val durSecs = item.optLong("durationSeconds", 0L).takeIf { it > 0L }
                    ?: item.optDouble("duration", 0.0).toLong().takeIf { it > 0L }
                fun optionalString(name: String): String? = item.optString(name).takeIf { it.isNotBlank() && it != "null" }?.take(256)
                val openGraphImg = payload.optJSONObject("openGraph")?.optString("og:image")
                    ?: payload.optJSONObject("openGraph")?.optString("twitter:image")
                val thumbCandidate = optionalString("thumbnailUrl")
                    ?: optionalString("thumbnail")
                    ?: optionalString("poster")
                    ?: optionalString("ogImage")
                    ?: openGraphImg?.takeIf { it.isNotBlank() && it != "null" }
                val detectedReferer = item.optString("requestReferer")
                    .take(8192)
                    .takeIf(BrowserMediaCoordinator::isSafeHttpReferer)
                    ?.ifBlank { null }
                    ?: messagePageUrl.takeIf(BrowserMediaCoordinator::isSafeHttpReferer)?.ifBlank { null }
                    ?: currentTab.url
                add(DetectedMedia(
                    url = uri,
                    mimeType = mime,
                    format = format,
                    title = item.optString("title").take(120).takeUnless { it == "null" }.orEmpty(),
                    width = item.optInt("width").coerceIn(0, 16384),
                    height = item.optInt("height").coerceIn(0, 16384),
                    videoId = item.optString("videoId").take(256).takeUnless { it == "null" }.orEmpty(),
                    sizeBytes = item.optLong("sizeBytes").takeIf { it > 0L },
                    thumbnailUrl = thumbCandidate?.takeIf { BrowserMediaCoordinator.isSafeHttpUrl(it) },
                    author = optionalString("author"),
                    durationSeconds = durSecs,
                    kind = optionalString("kind").orEmpty(),
                    streamType = optionalString("streamType").orEmpty(),
                    formatId = optionalString("formatId"),
                    representationId = optionalString("representationId"),
                    itag = item.optInt("itag").takeIf { it > 0 },
                    bitrate = item.optLong("bitrate").takeIf { it > 0L },
                    fps = item.optInt("fps").takeIf { it > 0 },
                    videoCodec = optionalString("videoCodec"),
                    audioCodec = optionalString("audioCodec"),
                    codecString = optionalString("codecString"),
                    hasAudio = item.opt("hasAudio") as? Boolean,
                    hasVideo = item.opt("hasVideo") as? Boolean,
                    audioGroupId = optionalString("audioGroupId"),
                    videoGroupId = optionalString("videoGroupId"),
                    pairingGroupId = optionalString("pairingGroupId"),
                    audioQuality = optionalString("audioQuality"),
                    language = optionalString("language"),
                    audioTrackId = optionalString("audioTrackId"),
                    isAdaptive = item.opt("isAdaptive") as? Boolean,
                    isLive = item.opt("isLive") as? Boolean,
                    requestReferer = detectedReferer,
                    requestHeadersJson = item.optString("requestHeadersJson").take(4096),
                ))
            }
        }.distinctBy { BrowserMediaCoordinator.detectedMediaIdentity(it) }
            .filterNot { it.format == "HLS" && viewModel.isSuppressedHlsVariantUrl(it.url) }
            .take(BrowserViewModel.MAX_DETECTED_MEDIA)
        viewModel.updateSession(session) { tab ->
            val mergedByIdentity = LinkedHashMap<String, DetectedMedia>()
            (tab.detectedMedia + detected).forEach { item ->
                val identity = BrowserMediaCoordinator.detectedMediaIdentity(item)
                val representation = item.representationId ?: item.formatId ?: item.itag?.toString()
                val compatible = mergedByIdentity.entries.firstOrNull { (_, old) ->
                    if (old.url != item.url) return@firstOrNull false
                    val oldRepresentation = old.representationId ?: old.formatId ?: old.itag?.toString()
                    representation.isNullOrBlank() || oldRepresentation.isNullOrBlank() || representation == oldRepresentation
                }
                val key = compatible?.key ?: identity
                val existing = compatible?.value ?: mergedByIdentity[key]
                val merged = if (existing == null) item else BrowserMediaCoordinator.mergeDetectedMedia(existing, item)
                if (compatible != null && key != identity && !representation.isNullOrBlank()) {
                    mergedByIdentity.remove(key)
                    mergedByIdentity[identity] = merged
                } else mergedByIdentity[key] = merged
            }
            val next = mergedByIdentity.values.toList().takeLast(BrowserViewModel.MAX_DETECTED_MEDIA)
            tab.copy(detectedMedia = next)
        }
        val updatedTab = viewModel._tabs.value.firstOrNull { it.session === session }
        val openPrompt = viewModel._socialMediaDownloadPrompt.value
        if (messageType == "espium-media" && updatedTab != null && openPrompt != null && BrowserMediaCoordinator.sameMediaPage(openPrompt.pageUrl, updatedTab.url)) {
            val realTitle = updatedTab.title.takeIf { it.isNotBlank() && !it.startsWith("http", true) }
                ?.removeSuffix(" | Facebook")?.removeSuffix(" • Instagram")?.trim()
                ?: openPrompt.title
            val hasDownloadableStreams = updatedTab.detectedMedia.any {
                it.format in setOf("HLS", "DASH") || viewModel.isDirectVideoMedia(it)
            }
            viewModel.buildAndShowSocialMediaPrompt(
                title = realTitle,
                pageUrl = openPrompt.pageUrl,
                detectedMediaList = updatedTab.detectedMedia,
                thumbnailUrl = openPrompt.thumbnailUrl,
                sourceName = openPrompt.sourceName,
                isResolving = if (hasDownloadableStreams) false else openPrompt.isResolving,
                resolutionMessage = if (hasDownloadableStreams) null else openPrompt.resolutionMessage,
            )
        }
        val privateMode = currentTab.privateMode
        detected.asSequence()
            .filter { it.format == "HLS" }
            .forEach { viewModel.suppressNestedHlsVariants(session, it, privateMode) }
        if (messageType == "espium-media-open") {
            val clickedVideoId = payload.optString("videoId")
            val tabMedia = updatedTab?.detectedMedia ?: currentTab.detectedMedia
            var clickedItems = if (clickedVideoId.isNotBlank()) {
                tabMedia.filter { it.videoId == clickedVideoId || it.videoId.isBlank() }
            } else {
                tabMedia
            }
            if (clickedItems.isEmpty()) {
                clickedItems = detected.ifEmpty { tabMedia }
            }
            viewModel.viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                viewModel.showWebsiteVideoDownloadPrompt(currentTab, clickedItems)
            }
        }
        return null
    }

    fun loadWithMediaDetector(session: GeckoSession, url: String) {
        mediaDetectorExtension?.let { extension ->
            openSessionWithExtension(session, extension, url)
            return
        }
        pendingMediaLoads.removeAll { it.first === session }
        pendingMediaLoads += session to url
        startMediaDetectorInstall()
    }

    fun startMediaDetectorInstall() {
        if (mediaDetectorExtension != null || mediaDetectorInstallStarted) return
        mediaDetectorInstallStarted = true
        viewModel.runtime.webExtensionController.ensureBuiltIn(BrowserViewModel.MEDIA_DETECTOR_URI, BrowserViewModel.MEDIA_DETECTOR_ID).accept(
            { extension ->
                if (extension == null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        pendingMediaLoads.toList().forEach { (target, targetUrl) ->
                            if (!target.isOpen) target.open(viewModel.runtime)
                            target.loadUri(targetUrl)
                        }
                        pendingMediaLoads.clear()
                        mediaDetectorInstallStarted = false
                    }
                } else {
                    viewModel.runtime.webExtensionController.setAllowedInPrivateBrowsing(extension, true).accept(
                        { ready -> finishMediaDetectorInstall(ready ?: extension) },
                        { error ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                viewModel._downloadMessage.value = "Private media detection isn't available: ${error?.message ?: "permission setup failed"}"
                                finishMediaDetectorInstall(extension)
                            }
                        },
                    )
                }
            },
            { error ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    val queued = pendingMediaLoads.toList()
                    pendingMediaLoads.clear()
                    mediaDetectorInstallStarted = false
                    queued.forEach { (target, targetUrl) ->
                        if (!target.isOpen) target.open(viewModel.runtime)
                        target.loadUri(targetUrl)
                    }
                    viewModel._downloadMessage.value = "Media detection couldn't start: ${error?.message ?: "extension install failed"}"
                }
            },
        )
    }

    private fun finishMediaDetectorInstall(extension: WebExtension) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            mediaDetectorExtension = extension
            val queued = pendingMediaLoads.toList()
            pendingMediaLoads.clear()
            queued.forEach { (target, targetUrl) -> openSessionWithExtension(target, extension, targetUrl) }
        }
    }

    private fun openSessionWithExtension(session: GeckoSession, extension: WebExtension, url: String) {
        session.webExtensionController.setMessageDelegate(extension, this, BrowserViewModel.MEDIA_DETECTOR_NATIVE_APP)
        if (!session.isOpen) session.open(viewModel.runtime)
        session.loadUri(url)
    }

}
