package com.aroet.espium.browser

import android.net.Uri
import java.net.URI
import java.util.Locale

/** Pure validation and identity rules for media reported by GeckoView and the page detector. */
internal object BrowserMediaCoordinator {
    fun sameMediaPage(messageUrl: String, currentUrl: String): Boolean {
        if (messageUrl.isBlank() || currentUrl.isBlank()) return false
        fun normalizeHost(host: String): String = when {
            host == "twitter.com" || host.endsWith(".twitter.com") || host == "x.com" || host.endsWith(".x.com") || host == "t.co" -> "x.com"
            host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.com" || host.endsWith(".fb.com") || host == "fb.watch" || host.endsWith(".fb.watch") -> "facebook.com"
            host == "instagram.com" || host.endsWith(".instagram.com") || host == "instagr.am" -> "instagram.com"
            host == "tiktok.com" || host.endsWith(".tiktok.com") -> "tiktok.com"
            host == "reddit.com" || host.endsWith(".reddit.com") || host == "redd.it" || host == "v.redd.it" -> "reddit.com"
            host == "pinterest.com" || host.endsWith(".pinterest.com") || host == "pin.it" -> "pinterest.com"
            host == "vimeo.com" || host.endsWith(".vimeo.com") -> "vimeo.com"
            host == "dailymotion.com" || host.endsWith(".dailymotion.com") || host == "dai.ly" -> "dailymotion.com"
            else -> host.removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
        }

        fun extractMediaId(uri: Uri, normalizedHost: String): String? = runCatching {
            val path = uri.path.orEmpty()
            when (normalizedHost) {
                "x.com" -> Regex("/status/(\\d+)").find(path)?.groupValues?.get(1)
                "facebook.com" -> {
                    Regex("/(?:videos|reel|reels|posts)/(\\d+)").find(path)?.groupValues?.get(1)
                        ?: uri.getQueryParameter("v")?.takeIf(String::isNotBlank)
                        ?: path.removePrefix("/").takeIf { it.isNotBlank() && !it.contains('/') }
                }
                "instagram.com" -> Regex("/(?:p|reel|reels|tv)/([\\w-]+)").find(path)?.groupValues?.get(1)
                "tiktok.com" -> Regex("/(?:video|v)/(\\d+)").find(path)?.groupValues?.get(1)
                "reddit.com" -> Regex("/comments/([\\w-]+)").find(path)?.groupValues?.get(1)
                "vimeo.com" -> Regex("/(\\d+)").find(path)?.groupValues?.get(1)
                "dailymotion.com" -> Regex("/(?:video|hub)/([\\w-]+)").find(path)?.groupValues?.get(1)
                "pinterest.com" -> Regex("/pin/(\\d+)").find(path)?.groupValues?.get(1)
                else -> null
            }
        }.getOrNull()

        fun canonical(raw: String): Pair<String, String>? = runCatching {
            val uri = Uri.parse(raw)
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return@runCatching null
            val rawHost = uri.host?.lowercase(Locale.ROOT) ?: return@runCatching null
            if (scheme !in setOf("http", "https")) return@runCatching null
            val host = normalizeHost(rawHost)
            val mediaId = extractMediaId(uri, host)
            val path = uri.encodedPath.orEmpty().trimEnd('/')
            host to (mediaId ?: path)
        }.getOrNull()

        val sent = canonical(messageUrl) ?: return false
        val current = canonical(currentUrl) ?: return false
        return sent.first == current.first && sent.second == current.second
    }

    fun isSafeHttpUrl(raw: String): Boolean = runCatching {
        val trimmed = raw.trim()
        val fixed = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        val uri = Uri.parse(fixed)
        (uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https", "blob", "data") || uri.scheme.isNullOrBlank()) &&
            !uri.encodedAuthority.orEmpty().contains('@') && raw.length <= 8192
    }.getOrDefault(false)

    fun isSafeHttpReferer(raw: String): Boolean = runCatching {
        val uri = URI(raw.trim())
        uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port <= 65535
    }.getOrDefault(false)

    fun detectedMediaIdentity(media: DetectedMedia): String {
        val representation = media.representationId ?: media.formatId ?: media.itag?.toString()
        return buildString {
            append(media.url).append('|')
            if (!representation.isNullOrBlank()) append("rep:").append(representation)
            else append(media.kind).append('|').append(media.streamType).append('|').append(media.format)
                .append('|').append(media.mimeType).append('|').append(media.width).append('x').append(media.height)
                .append('|').append(media.videoCodec.orEmpty()).append('|').append(media.audioCodec.orEmpty())
        }
    }

    fun mergeDetectedMedia(old: DetectedMedia, fresh: DetectedMedia): DetectedMedia {
        return fresh.copy(
            title = fresh.title.ifBlank { old.title },
            width = fresh.width.takeIf { it > 0 } ?: old.width,
            height = fresh.height.takeIf { it > 0 } ?: old.height,
            videoId = fresh.videoId.ifBlank { old.videoId },
            sizeBytes = fresh.sizeBytes ?: old.sizeBytes,
            thumbnailUrl = fresh.thumbnailUrl ?: old.thumbnailUrl,
            author = fresh.author ?: old.author,
            durationSeconds = fresh.durationSeconds ?: old.durationSeconds,
            kind = fresh.kind.ifBlank { old.kind },
            streamType = fresh.streamType.ifBlank { old.streamType },
            formatId = fresh.formatId ?: old.formatId,
            representationId = fresh.representationId ?: old.representationId,
            itag = fresh.itag ?: old.itag,
            bitrate = fresh.bitrate ?: old.bitrate,
            fps = fresh.fps ?: old.fps,
            videoCodec = fresh.videoCodec ?: old.videoCodec,
            audioCodec = fresh.audioCodec ?: old.audioCodec,
            codecString = fresh.codecString ?: old.codecString,
            hasAudio = fresh.hasAudio ?: old.hasAudio,
            hasVideo = fresh.hasVideo ?: old.hasVideo,
            audioGroupId = fresh.audioGroupId ?: old.audioGroupId,
            videoGroupId = fresh.videoGroupId ?: old.videoGroupId,
            pairingGroupId = fresh.pairingGroupId ?: old.pairingGroupId,
            audioQuality = fresh.audioQuality ?: old.audioQuality,
            language = fresh.language ?: old.language,
            audioTrackId = fresh.audioTrackId ?: old.audioTrackId,
            isAdaptive = fresh.isAdaptive ?: old.isAdaptive,
            isLive = fresh.isLive ?: old.isLive,
            requestReferer = fresh.requestReferer.ifBlank { old.requestReferer },
        )
    }

}
