package com.aroet.espium.browser

import java.net.URI
import java.util.Locale

internal data class MediaResource(
    val url: String,
    val rangeStart: Long? = null,
    val rangeLength: Long? = null,
    val keyUrl: String? = null,
    val iv: ByteArray? = null,
    val sequenceNumber: Long? = null,
    val presentationTimeUs: Long? = null,
    val durationUs: Long? = null,
    val initializationResource: MediaResource? = null,
    val discontinuitySequence: Long? = null,
    val programDateTimeMs: Double? = null,
)

internal data class HlsMediaPlaylist(
    val initializationResource: MediaResource?,
    val segments: List<MediaResource>,
    val mediaSequence: Long,
    val playlistType: String?,
    val hasEndList: Boolean,
    val hasDiscontinuities: Boolean = false,
    val hasChangingInitializationMaps: Boolean = false,
) {
    val isLiveOrIncomplete: Boolean get() = !hasEndList

    fun requireCompleteForDownload(): HlsMediaPlaylist {
        require(hasEndList) {
            when (playlistType) {
                "EVENT" -> "This HLS event is still in progress. Wait for it to end before downloading the complete video."
                "VOD" -> "This HLS VOD playlist is missing #EXT-X-ENDLIST, so it may be incomplete and can't be saved safely."
                else -> "Live or incomplete HLS playlists can't be saved as complete videos yet."
            }
        }
        return this
    }
}

/** Parses media playlists used by Android's authoritative HLS downloader. */
internal object HlsPlaylistParser {
    private const val MAX_SEGMENTS = 30_000

    private data class ByteRange(val length: Long, val start: Long)

    fun parse(text: String, baseUrl: String): HlsMediaPlaylist {
        val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        require(lines.firstOrNull()?.equals("#EXTM3U", true) == true) { "Not an HLS playlist" }
        require(lines.none { it.startsWith("#EXT-X-I-FRAMES-ONLY", true) }) {
            "HLS I-frame-only playlists aren't full video streams."
        }

        var mediaSequence = 0L
        var sequence = 0L
        var playlistType: String? = null
        var keyUrl: String? = null
        var explicitIv: ByteArray? = null
        var pendingRange: String? = null
        var pendingDurationUs: Long? = null
        var pendingProgramDateTimeMs: Double? = null
        var initializationResource: MediaResource? = null
        var firstInitializationIdentity: String? = null
        var hasChangingInitializationMaps = false
        var discontinuitySequence = 0L
        var hasDiscontinuities = false
        var hasUnmatchedLowLatencyParts = false
        val rangeEndsByUrl = mutableMapOf<String, Long>()
        val segments = mutableListOf<MediaResource>()

        for (line in lines.drop(1)) {
            when {
                line.startsWith("#EXT-X-PLAYLIST-TYPE:", true) -> {
                    val value = line.substringAfter(':').uppercase()
                    require(value == "VOD" || value == "EVENT") { "Invalid HLS playlist type" }
                    playlistType = value
                }
                line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:", true) -> {
                    discontinuitySequence = line.substringAfter(':').toLongOrNull()
                        ?: throw IllegalArgumentException("Invalid HLS discontinuity sequence")
                    require(discontinuitySequence >= 0L) { "Invalid HLS discontinuity sequence" }
                }
                line.equals("#EXT-X-DISCONTINUITY", true) -> {
                    require(discontinuitySequence < Long.MAX_VALUE) { "HLS discontinuity sequence is too large" }
                    discontinuitySequence++
                    hasDiscontinuities = true
                }
                line.startsWith("#EXTINF:", true) -> {
                    require(pendingDurationUs == null) { "HLS playlist has consecutive EXTINF tags" }
                    val durationText = line.substringAfter(':').substringBefore(',').trim()
                    val duration = durationText.toDoubleOrNull()
                    require(duration != null && duration.isFinite() && duration > 0.0) { "Invalid HLS segment duration" }
                    val durationUs = duration * 1_000_000.0
                    require(durationUs < Long.MAX_VALUE.toDouble()) { "HLS segment duration is too large" }
                    pendingDurationUs = durationUs.toLong().coerceAtLeast(1L)
                }
                line.startsWith("#EXT-X-PROGRAM-DATE-TIME:", true) -> {
                    val dateText = line.substringAfter(':').trim()
                    val date = runCatching { java.time.Instant.parse(dateText) }.getOrNull()
                        ?: runCatching { java.time.OffsetDateTime.parse(dateText).toInstant() }.getOrNull()
                    pendingProgramDateTimeMs = date?.toEpochMilli()?.toDouble()
                }
                line.startsWith("#EXT-X-PART:", true) -> hasUnmatchedLowLatencyParts = true
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", true) -> {
                    mediaSequence = line.substringAfter(':').toLongOrNull()
                        ?: throw IllegalArgumentException("Invalid HLS media sequence")
                    require(mediaSequence >= 0L) { "Invalid HLS media sequence" }
                    sequence = mediaSequence
                }
                line.startsWith("#EXT-X-SESSION-KEY:", true) -> {
                    val attributes = parseAttributes(line.substringAfter(':'))
                    if (keyUrl == null) {
                        keyUrl = attributes["URI"]?.let { resolve(baseUrl, it) }
                        explicitIv = attributes["IV"]?.let(::parseIv)
                    }
                }
                line.startsWith("#EXT-X-KEY:", true) -> {
                    val attributes = parseAttributes(line.substringAfter(':'))
                    when (attributes["METHOD"]?.uppercase()) {
                        "NONE" -> { keyUrl = null; explicitIv = null }
                        else -> {
                            keyUrl = attributes["URI"]?.let { resolve(baseUrl, it) }
                            explicitIv = attributes["IV"]?.let(::parseIv)
                        }
                    }
                }
                line.startsWith("#EXT-X-MAP:", true) -> {
                    val attributes = parseAttributes(line.substringAfter(':'))
                    val uri = attributes["URI"]?.let { resolve(baseUrl, it) }
                        ?: throw IllegalArgumentException("HLS initialization map URI is missing")
                    val range = attributes["BYTERANGE"]?.let { parseRange(it, uri, rangeEndsByUrl) }
                    require(keyUrl == null || range == null || range.length % 16L == 0L) {
                        "Encrypted HLS initialization byte ranges must contain complete AES blocks."
                    }
                    if (keyUrl != null) require(explicitIv != null) {
                        "Encrypted HLS initialization maps require an explicit IV."
                    }
                    val map = MediaResource(
                        url = uri,
                        rangeStart = range?.start,
                        rangeLength = range?.length,
                        keyUrl = keyUrl,
                        iv = explicitIv?.copyOf(),
                    )
                    if (firstInitializationIdentity == null) firstInitializationIdentity = mapIdentity(map)
                    else if (firstInitializationIdentity != mapIdentity(map)) hasChangingInitializationMaps = true
                    if (segments.any { it.initializationResource == null }) hasChangingInitializationMaps = true
                    initializationResource = map
                }
                line.startsWith("#EXT-X-BYTERANGE:", true) -> {
                    require(pendingRange == null) { "HLS playlist has more than one pending byte range" }
                    pendingRange = line.substringAfter(':')
                }
                line.startsWith("#EXT-X-ENDLIST", true) -> Unit
                !line.startsWith('#') -> {
                    val durationUs = pendingDurationUs
                        ?: throw IllegalArgumentException("HLS media segment is missing its EXTINF duration")
                    val startUs = segments.lastOrNull()?.let { previous ->
                        try { Math.addExact(previous.presentationTimeUs ?: 0L, previous.durationUs ?: 0L) }
                        catch (_: ArithmeticException) { throw IllegalArgumentException("HLS playlist timeline is too long") }
                    } ?: 0L
                    val url = resolve(baseUrl, line)
                    val path = URI(url).path.orEmpty().lowercase(Locale.ROOT)
                    val fragmentedMp4 = path.endsWith(".m4s") || path.endsWith(".cmfv") ||
                        path.endsWith(".cmfa") || path.endsWith(".fmp4")
                    require(!fragmentedMp4 || initializationResource != null) {
                        "Fragmented MP4 HLS segment is missing its active #EXT-X-MAP initialization section."
                    }
                    if (segments.firstOrNull()?.initializationResource?.let(::mapIdentity) !=
                        initializationResource?.let(::mapIdentity) && segments.isNotEmpty()) {
                        hasChangingInitializationMaps = true
                    }
                    val range = pendingRange?.let { parseRange(it, url, rangeEndsByUrl) }
                    val iv = explicitIv?.copyOf() ?: keyUrl?.let { sequenceIv(sequence) }
                    require(keyUrl == null || range == null || range.length % 16L == 0L) {
                        "Encrypted HLS byte ranges must contain complete AES blocks."
                    }
                    require(segments.size < MAX_SEGMENTS) { "HLS playlist has too many media segments" }
                    segments += MediaResource(
                        url = url,
                        rangeStart = range?.start,
                        rangeLength = range?.length,
                        keyUrl = keyUrl,
                        iv = iv,
                        sequenceNumber = sequence,
                        presentationTimeUs = startUs,
                        durationUs = durationUs,
                        initializationResource = initializationResource,
                        discontinuitySequence = discontinuitySequence,
                        programDateTimeMs = pendingProgramDateTimeMs,
                    )
                    hasUnmatchedLowLatencyParts = false
                    pendingRange = null
                    pendingDurationUs = null
                    pendingProgramDateTimeMs = pendingProgramDateTimeMs?.plus(durationUs / 1_000.0)
                    if (sequence == Long.MAX_VALUE) {
                        throw IllegalArgumentException("HLS media sequence is too large")
                    }
                    sequence++
                }
            }
        }

        require(pendingRange == null) { "HLS playlist ends with an unused byte range" }
        require(pendingDurationUs == null) { "HLS playlist ends before its segment URL" }
        require(!hasUnmatchedLowLatencyParts) {
            "This HLS playlist ends with low-latency parts but no completed parent segment; downloading those partial fragments isn't supported safely yet."
        }
        require(segments.isNotEmpty()) { "HLS playlist contains no media segments" }
        if (segments.any { resource ->
                val path = runCatching { URI(resource.url).path.orEmpty() }.getOrDefault("").lowercase()
                resource.initializationResource == null &&
                    (path.endsWith(".m4s") || path.endsWith(".cmfv") || path.endsWith(".cmfa") || path.endsWith(".fmp4"))
            }) {
            throw IllegalArgumentException("Fragmented MP4 HLS playlist is missing its #EXT-X-MAP initialization section.")
        }
        val endList = lines.any { it.equals("#EXT-X-ENDLIST", true) }
        require(playlistType != "VOD" || endList) {
            "This HLS VOD playlist is missing #EXT-X-ENDLIST, so it may be incomplete and can't be saved safely."
        }
        return HlsMediaPlaylist(
            initializationResource, segments, mediaSequence, playlistType, endList,
            hasDiscontinuities, hasChangingInitializationMaps,
        )
    }

    private fun parseRange(value: String, url: String, previousEnds: MutableMap<String, Long>): ByteRange {
        val match = Regex("^(\\d+)(?:@(\\d+))?$").matchEntire(value.trim())
            ?: throw IllegalArgumentException("Invalid HLS byte range")
        val length = match.groupValues[1].toLongOrNull()
            ?: throw IllegalArgumentException("Invalid HLS byte range")
        require(length > 0L) { "Invalid HLS byte range" }
        val explicitStart = match.groupValues[2].takeIf(String::isNotEmpty)?.toLongOrNull()
        val start = explicitStart ?: previousEnds[url]
            ?: throw IllegalArgumentException("Implicit HLS byte range has no previous range for this resource")
        require(start >= 0L) { "Invalid HLS byte range" }
        val end = try { Math.addExact(start, length) } catch (_: ArithmeticException) {
            throw IllegalArgumentException("HLS byte range is too large")
        }
        previousEnds[url] = end
        return ByteRange(length, start)
    }

    private fun parseAttributes(value: String): Map<String, String> {
        val regex = Regex("([A-Z0-9-]+)=(\\\"[^\\\"]*\\\"|[^,]*)", RegexOption.IGNORE_CASE)
        return regex.findAll(value).associate { match ->
            match.groupValues[1].uppercase() to match.groupValues[2].trim().trim('"')
        }
    }

    private fun parseIv(value: String): ByteArray {
        val hex = value.removePrefix("0x").removePrefix("0X").padStart(32, '0')
        require(hex.length == 32 && hex.all { it.digitToIntOrNull(16) != null }) { "Invalid HLS AES IV" }
        return ByteArray(16) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private fun mapIdentity(resource: MediaResource): String = buildString {
        append(resource.url)
        append('|').append(resource.rangeStart ?: -1L)
        append('|').append(resource.rangeLength ?: -1L)
        append('|').append(resource.keyUrl.orEmpty())
        append('|').append(resource.iv?.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }.orEmpty())
    }

    private fun sequenceIv(sequence: Long): ByteArray = ByteArray(16).also { bytes ->
        var value = sequence
        for (index in bytes.indices.reversed()) {
            bytes[index] = (value and 0xff).toByte()
            value = value ushr 8
        }
    }

    private fun resolve(baseUrl: String, reference: String): String =
        BrowserManifestParser.resolveMediaUrl(baseUrl, reference)
}

internal fun selectHlsAudioVariant(
    audioGroupId: String?,
    audioVariants: List<HlsAudioVariant>,
): HlsAudioVariant? {
    val groupId = audioGroupId?.takeIf(String::isNotBlank) ?: return null
    val matchingGroup = audioVariants.filter { it.groupId == groupId }
    return matchingGroup.firstOrNull { it.isDefault } ?: matchingGroup.firstOrNull()
}
