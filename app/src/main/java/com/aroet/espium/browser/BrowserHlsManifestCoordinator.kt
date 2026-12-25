@file:Suppress("DEPRECATION", "OPT_IN_USAGE", "OPT_IN_USAGE_ERROR", "OPT_IN_IS_NOT_ENABLED")

package com.aroet.espium.browser

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

/** HLS playlist nesting support used to keep master playlists as the download choice. */
internal fun BrowserViewModel.coordinateSuppressNestedHlsVariants(
    session: GeckoSession,
    media: DetectedMedia,
    privateMode: Boolean,
) {
    if (media.format != "HLS") return
    val requestKey = "${System.identityHashCode(session)}:${media.url}"
    if (!claimHlsManifestScan(requestKey)) return

    val referer = media.requestReferer.ifBlank { _tabs.value.firstOrNull { it.session === session }?.url.orEmpty() }
    viewModelScope.launch(Dispatchers.IO) {
        var parsedSuccessfully = false
        try {
            val response = fetchGeckoResource(
                media.url,
                privateMode,
                referer,
                requestHeadersJson = media.requestHeadersJson,
            )
            if (response.statusCode !in 200..299) return@launch
            val body = response.body ?: return@launch
            val text = body.use(::readBoundedMediaManifest)
            val childUrls = BrowserManifestParser.parseHlsVariants(
                text,
                media.url,
                BrowserViewModel.MAX_HLS_VARIANTS,
            ).asSequence()
                .filter { it.label != "Source playlist" }
                .map { it.url }
                .toSet() + BrowserManifestParser.parseHlsAudioVariants(text, media.url).map { it.url }
            parsedSuccessfully = true

            if (childUrls.isNotEmpty()) {
                rememberSuppressedHlsVariantUrls(childUrls)
                updateSession(session) { tab ->
                    tab.copy(detectedMedia = tab.detectedMedia.filterNot {
                        it.format == "HLS" && it.url != media.url && it.url in childUrls
                    })
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A failed fetch is retried after a short cooldown when the detector reports the URL again.
        } finally {
            completeHlsManifestScan(requestKey, parsedSuccessfully)
        }
    }
}

private const val HLS_SCAN_SUCCESS_TTL_MS = 5 * 60 * 1000L
private const val HLS_SCAN_RETRY_DELAY_MS = 15 * 1000L
private const val MAX_HLS_SCAN_CACHE_ENTRIES = 512
private val hlsManifestScanLock = Any()
private val hlsManifestScansInFlight = ConcurrentHashMap.newKeySet<String>()
private val hlsManifestScanExpirations = LinkedHashMap<String, Long>()

private fun claimHlsManifestScan(key: String): Boolean = synchronized(hlsManifestScanLock) {
    val now = System.currentTimeMillis()
    hlsManifestScanExpirations.entries.removeAll { it.value <= now }
    if (!hlsManifestScansInFlight.add(key)) return@synchronized false
    val expiresAt = hlsManifestScanExpirations[key]
    if (expiresAt != null && expiresAt > now) {
        hlsManifestScansInFlight.remove(key)
        return@synchronized false
    }
    hlsManifestScanExpirations[key] = now + HLS_SCAN_RETRY_DELAY_MS
    while (hlsManifestScanExpirations.size > MAX_HLS_SCAN_CACHE_ENTRIES) {
        val oldest = hlsManifestScanExpirations.entries.iterator()
        if (!oldest.hasNext()) break
        oldest.next()
        oldest.remove()
    }
    true
}

private fun completeHlsManifestScan(key: String, successful: Boolean) = synchronized(hlsManifestScanLock) {
    hlsManifestScansInFlight.remove(key)
    hlsManifestScanExpirations[key] = System.currentTimeMillis() +
        if (successful) HLS_SCAN_SUCCESS_TTL_MS else HLS_SCAN_RETRY_DELAY_MS
    while (hlsManifestScanExpirations.size > MAX_HLS_SCAN_CACHE_ENTRIES) {
        val oldest = hlsManifestScanExpirations.entries.iterator()
        if (!oldest.hasNext()) break
        oldest.next()
        oldest.remove()
    }
}

private val suppressedHlsVariantUrls = LinkedHashSet<String>()
private val suppressedHlsVariantUrlsLock = Any()

internal fun BrowserViewModel.coordinateRememberSuppressedHlsVariantUrls(urls: Set<String>) {
    synchronized(suppressedHlsVariantUrlsLock) {
        suppressedHlsVariantUrls.addAll(urls)
        while (suppressedHlsVariantUrls.size > BrowserViewModel.MAX_SUPPRESSED_HLS_VARIANT_URLS) {
            val oldest = suppressedHlsVariantUrls.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
    }
}

internal fun BrowserViewModel.coordinateIsSuppressedHlsVariantUrl(url: String): Boolean =
    synchronized(suppressedHlsVariantUrlsLock) { url in suppressedHlsVariantUrls }
