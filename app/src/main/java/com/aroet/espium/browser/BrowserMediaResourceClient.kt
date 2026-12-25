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

/** Gecko-backed resource fetches, range requests, and manifest clock/playlist utilities. */
internal fun browserRequestOrigin(rawUrl: String): String? = runCatching {
    val uri = Uri.parse(rawUrl)
    val scheme = uri.scheme?.lowercase(Locale.ROOT)?.takeIf { it == "http" || it == "https" } ?: return@runCatching null
    val host = uri.host?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return@runCatching null
    val port = uri.port
    val defaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
    "$scheme://$host" + if (port != -1 && !defaultPort) ":$port" else ""
}.getOrNull()

internal suspend fun BrowserViewModel.coordinateFetchGeckoRange(task: DownloadEntry, range: String): WebResponse =
    suspendCancellableCoroutine { continuation ->
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (!continuation.isActive) return@post
            try {
                val builder = org.mozilla.geckoview.WebRequest.Builder(task.sourceUrl)
                    .header("Accept-Encoding", "identity")
                    .header("Range", range)
                if (task.requestReferer.isNotBlank()) builder.header("Referer", task.requestReferer)
                when {
                    task.etag.isNotBlank() -> builder.header("If-Range", task.etag)
                    task.lastModified.isNotBlank() -> builder.header("If-Range", task.lastModified)
                }
                val flags = if (task.privateMode) GeckoWebExecutor.FETCH_FLAGS_PRIVATE else GeckoWebExecutor.FETCH_FLAGS_NONE
                GeckoWebExecutor(runtime).fetch(builder.build(), flags).accept(
                    { response ->
                        if (response == null) {
                            if (continuation.isActive) continuation.resumeWithException(IllegalStateException("GeckoView returned no download response"))
                        } else if (continuation.isActive) continuation.resume(response)
                        else response.body?.let { body -> runCatching { body.close() } }
                    },
                    { error ->
                        if (continuation.isActive) {
                            continuation.resumeWithException(error ?: IllegalStateException("GeckoView could not resume the download"))
                        }
                    },
                )
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
    }

internal const val DEFAULT_BROWSER_USER_AGENT = "Mozilla/5.0 (Android 14; Mobile; rv:128.0) Gecko/128.0 Firefox/128.0"

internal fun applyGeckoRequestHeadersFromJson(builder: org.mozilla.geckoview.WebRequest.Builder, requestHeadersJson: String) {
    var hasUserAgent = false
    if (requestHeadersJson.isNotBlank()) {
        runCatching {
            val json = org.json.JSONObject(requestHeadersJson)
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.optString(key)
                if (key.isNotBlank() && value.isNotBlank()) {
                    val lowerKey = key.lowercase(Locale.ROOT)
                    if (lowerKey == "user-agent") hasUserAgent = true
                    if (lowerKey !in setOf("host", "content-length", "accept-encoding", "connection", "referer", "origin")) {
                        builder.header(key, value)
                    }
                }
            }
        }
    }
    if (!hasUserAgent) {
        builder.header("User-Agent", DEFAULT_BROWSER_USER_AGENT)
    }
}

internal suspend fun BrowserViewModel.coordinateFetchGeckoResource(
    url: String,
    privateMode: Boolean,
    referer: String,
    range: String? = null,
    requestHeadersJson: String = "",
): WebResponse {
    for (attempt in 0..2) {
        try {
            val response = fetchGeckoResourceOnce(url, privateMode, referer, range, requestHeadersJson)
            if (response.statusCode in setOf(401, 403)) {
                val activeUrl = activeTab?.url.orEmpty()
                val activeOrigin = browserRequestOrigin(activeUrl)
                val urlOrigin = browserRequestOrigin(url)
                val refererOrigin = browserRequestOrigin(referer)
                val refererDir = referer.takeIf { it.startsWith("http", true) }?.substringBeforeLast('/')?.let { "$it/" }
                val urlDir = url.takeIf { it.startsWith("http", true) }?.substringBeforeLast('/')?.let { "$it/" }

                val fallbackReferers = listOfNotNull(
                    referer.takeIf(String::isNotBlank),
                    refererDir,
                    refererOrigin?.let { "$it/" },
                    urlOrigin?.let { "$it/" },
                    urlDir,
                    activeUrl.takeIf(String::isNotBlank),
                    activeOrigin?.let { "$it/" },
                    "",
                ).filter { it.isNotBlank() || referer.isNotBlank() }.distinct().filter { it != referer }

                for (fallbackRef in fallbackReferers) {
                    val fallbackResponse = runCatching {
                        fetchGeckoResourceOnce(url, privateMode, fallbackRef, range, requestHeadersJson)
                    }.getOrNull() ?: continue
                    if (fallbackResponse.statusCode in 200..299) {
                        response.body?.let { runCatching { it.close() } }
                        return fallbackResponse
                    }
                    fallbackResponse.body?.let { runCatching { it.close() } }
                }
            }
            if (response.statusCode !in setOf(408, 429, 500, 502, 503, 504) || attempt == 2) return response
            response.body?.let { runCatching { it.close() } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (attempt == 2) throw error
        }
        delay(400L * (attempt + 1))
    }
    throw java.io.IOException("Video source is unavailable")
}

internal suspend fun BrowserViewModel.coordinateFetchGeckoResourceOnce(
    url: String,
    privateMode: Boolean,
    referer: String,
    range: String? = null,
    requestHeadersJson: String = "",
): WebResponse =
    suspendCancellableCoroutine { continuation ->
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (!continuation.isActive) return@post
            try {
                val builder = org.mozilla.geckoview.WebRequest.Builder(url)
                    .header("Accept-Encoding", "identity")

                var jsonReferer: String? = null
                var jsonOrigin: String? = null
                if (requestHeadersJson.isNotBlank()) {
                    runCatching {
                        val json = org.json.JSONObject(requestHeadersJson)
                        val keys = json.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val lowerK = k.lowercase(Locale.ROOT)
                            if (lowerK == "referer") jsonReferer = json.optString(k).takeIf(String::isNotBlank)
                            if (lowerK == "origin") jsonOrigin = json.optString(k).takeIf(String::isNotBlank)
                        }
                    }
                }

                val effectiveReferer = jsonReferer ?: referer
                if (effectiveReferer.isNotBlank()) {
                    builder.referrer(effectiveReferer)
                }

                val effectiveOrigin = jsonOrigin
                    ?: browserRequestOrigin(effectiveReferer)
                    ?: browserRequestOrigin(url)
                if (effectiveOrigin != null) {
                    builder.header("Origin", effectiveOrigin)
                }

                if (!range.isNullOrBlank()) builder.header("Range", range)
                applyGeckoRequestHeadersFromJson(builder, requestHeadersJson)
                val flags = if (privateMode) GeckoWebExecutor.FETCH_FLAGS_PRIVATE else GeckoWebExecutor.FETCH_FLAGS_NONE
                GeckoWebExecutor(runtime).fetch(builder.build(), flags).accept(
                    { response ->
                        if (response == null) {
                            if (continuation.isActive) continuation.resumeWithException(IllegalStateException("GeckoView returned no media response"))
                        } else if (continuation.isActive) continuation.resume(response)
                        else response.body?.let { body -> runCatching { body.close() } }
                    },
                    { error ->
                        if (continuation.isActive) continuation.resumeWithException(error ?: IllegalStateException("GeckoView could not fetch this media"))
                    },
                )
            } catch (error: Exception) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }
        }
    }

internal fun BrowserViewModel.coordinateReadBoundedMediaManifest(body: java.io.InputStream): String {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    var totalBytes = 0
    body.use { input ->
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count > BrowserViewModel.MAX_MEDIA_MANIFEST_BYTES - totalBytes) {
                throw java.io.IOException("Media playlist is too large to process safely")
            }
            output.write(buffer, 0, count)
            totalBytes += count
        }
    }
    return output.toString(Charsets.UTF_8.name())
}

internal suspend fun BrowserViewModel.coordinateFetchLiveHlsPlaylist(
    playlistUrl: String,
    task: DownloadEntry,
    referer: String,
    previous: HlsLivePlaylistSnapshot?,
): HlsLivePlaylistSnapshot {
    suspend fun load(url: String): String {
        val response = fetchGeckoResource(url, task.privateMode, referer)
        val body = response.body ?: throw java.io.IOException("Live HLS playlist has no response body")
        if (response.statusCode !in 200..299) {
            body.close()
            throw java.io.IOException("Live HLS playlist returned HTTP ${response.statusCode}")
        }
        return readBoundedMediaManifest(body)
    }

    val text = load(playlistUrl)
    try {
        return HlsLivePlaylistParser.parse(text, playlistUrl, previous)
    } catch (error: IllegalArgumentException) {
        val needsFullSnapshot = text.lineSequence().any { it.trim().startsWith("#EXT-X-SKIP:", true) } ||
            error.message.orEmpty().contains("previous playlist snapshot") ||
            error.message.orEmpty().contains("no longer overlaps the previous playlist")
        val fullUrl = withoutHlsDeltaRequestParameters(playlistUrl)
        if (!needsFullSnapshot || fullUrl == playlistUrl) throw error
        return HlsLivePlaylistParser.parse(load(fullUrl), fullUrl, previous)
    }
}

internal fun BrowserViewModel.coordinateWithoutHlsDeltaRequestParameters(url: String): String {
    val uri = runCatching { URI(url) }.getOrNull() ?: return url
    val query = uri.rawQuery ?: return url
    val pieces = query.split('&')
    val retained = pieces.filterNot { piece ->
        piece.substringBefore('=').lowercase(Locale.ROOT) in setOf("_hls_skip", "_hls_msn", "_hls_part")
    }
    if (retained.size == pieces.size) return url
    val base = url.substringBefore('?')
    val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
    val querySuffix = if (retained.isEmpty()) "" else "?${retained.joinToString("&")}" 
    return base + querySuffix + fragment
}

internal fun BrowserViewModel.coordinateParseHlsMediaPlaylist(text: String, baseUrl: String): HlsMediaPlaylist =
    HlsPlaylistParser.parse(text, baseUrl)

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal suspend fun BrowserViewModel.coordinateResolveDashClockOffsetUs(
    manifest: androidx.media3.exoplayer.dash.manifest.DashManifest,
    manifestUrl: String,
    privateMode: Boolean,
    referer: String,
    requestHeadersJson: String = "",
): Long {
    val timing = manifest.utcTiming ?: return 0L
    val scheme = timing.schemeIdUri.lowercase(Locale.ROOT)
    val localTimeAtSampleMs: Long
    val serverTimeMs: Long
    when {
        scheme.startsWith("urn:mpeg:dash:utc:direct:") -> {
            serverTimeMs = BrowserManifestParser.parseDashUtcInstantMillis(timing.value)
            localTimeAtSampleMs = System.currentTimeMillis()
        }
        scheme.startsWith("urn:mpeg:dash:utc:http-iso:") ||
            scheme.startsWith("urn:mpeg:dash:utc:http-xsdate:") ||
            scheme.startsWith("urn:mpeg:dash:utc:http-head:") -> {
            val timingUrl = runCatching { URI(manifestUrl).resolve(URI(timing.value)).toString() }
                .getOrElse { throw IllegalArgumentException("DASH UTC timing URL is invalid.") }
            require(BrowserMediaCoordinator.isSafeHttpUrl(timingUrl)) { "DASH UTC timing URL must use HTTP or HTTPS." }
            val requestStartMs = System.currentTimeMillis()
            val response = fetchGeckoResource(timingUrl, privateMode, referer, requestHeadersJson = requestHeadersJson)
            if (response.statusCode !in 200..299) {
                response.body?.close()
                throw java.io.IOException("DASH UTC timing endpoint returned HTTP ${response.statusCode}.")
            }
            val requestEndMs = System.currentTimeMillis()
            localTimeAtSampleMs = requestStartMs + (requestEndMs - requestStartMs) / 2L
            serverTimeMs = if (scheme.startsWith("urn:mpeg:dash:utc:http-head:")) {
                response.body?.close()
                val date = response.headers.entries.firstOrNull { it.key.equals("date", true) }?.value
                    ?: throw java.io.IOException("DASH HTTP-head UTC timing response has no Date header.")
                BrowserManifestParser.parseDashUtcInstantMillis(date)
            } else {
                val body = response.body ?: throw java.io.IOException("DASH UTC timing response has no body.")
                BrowserManifestParser.parseDashUtcInstantMillis(readBoundedMediaManifest(body))
            }
        }
        else -> throw IllegalArgumentException(
            "This Dynamic DASH stream uses an unsupported UTC timing scheme (${timing.schemeIdUri}).",
        )
    }
    val offsetMs = try { Math.subtractExact(serverTimeMs, localTimeAtSampleMs) }
    catch (_: ArithmeticException) { throw IllegalArgumentException("DASH UTC clock offset is too large.") }
    return try { Math.multiplyExact(offsetMs, 1_000L) }
    catch (_: ArithmeticException) { throw IllegalArgumentException("DASH UTC clock offset is too large.") }
}
