package com.aroet.espium.browser

import java.net.URI
import java.io.File
import java.time.Instant

internal data class HlsLiveSegment(
    val sequence: Long,
    val url: String,
    val durationSeconds: Double,
    val rangeStart: Long? = null,
    val rangeLength: Long? = null,
    val isGap: Boolean = false,
    val programDateTimeMs: Double? = null,
    val keyUrl: String? = null,
    val iv: ByteArray? = null,
    val explicitIv: ByteArray? = null,
    val initializationResource: MediaResource? = null,
    val discontinuitySequence: Long = 0L,
)

internal data class HlsLivePlaylistSnapshot(
    val mediaSequence: Long,
    val targetDurationSeconds: Double,
    val playlistType: String?,
    val hasEndList: Boolean,
    val segments: List<HlsLiveSegment>,
    val initializationResource: MediaResource? = null,
    val skippedSegmentCount: Long = 0L,
    val highestAdvertisedSequence: Long? = null,
) {
    val isFragmentedMp4: Boolean get() = initializationResource != null
}

internal data class HlsLivePlaylistUpdate(
    val newSegments: List<HlsLiveSegment>,
    val missedSequenceCount: Long,
)

/** Parses complete media segments from regular, delta, and low-latency HLS playlists. */
internal object HlsLivePlaylistParser {
    private const val MAX_SEGMENTS = 30_000

    fun parse(
        text: String,
        baseUrl: String,
        previousSnapshot: HlsLivePlaylistSnapshot? = null,
    ): HlsLivePlaylistSnapshot {
        val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        require(lines.firstOrNull()?.equals("#EXTM3U", true) == true) { "Not an HLS playlist" }
        require(lines.none { line ->
            line.startsWith("#EXT-X-STREAM-INF", true) || line.startsWith("#EXT-X-I-FRAMES-ONLY", true)
        }) { "Choose a media quality before starting a live recording." }
        var mediaSequence = 0L
        var hasMediaSequence = false
        var nextSequence = 0L
        var skippedSegmentCount = 0L
        var hasSkipTag = false
        var hasKeyTag = false
        var hasMapTag = false
        var hasDiscontinuitySequenceTag = false
        var targetDuration: Double? = null
        var playlistType: String? = null
        var pendingDuration: Double? = null
        var pendingRange: String? = null
        var pendingGap = false
        var nextProgramDateTimeMs: Double? = null
        var hasEndList = false
        var initializationResource: MediaResource? = null
        var keyUrl: String? = null
        var explicitIv: ByteArray? = null
        var discontinuitySequence = 0L
        var highestAdvertisedSequence: Long? = null
        val rangeEndsByUrl = mutableMapOf<String, Long>()
        val segments = ArrayList<HlsLiveSegment>()

        for (line in lines.drop(1)) {
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:", true) -> {
                    hasMediaSequence = true
                    mediaSequence = line.substringAfter(':').toLongOrNull()
                        ?: throw IllegalArgumentException("Invalid HLS media sequence")
                    require(mediaSequence >= 0L) { "Invalid HLS media sequence" }
                    nextSequence = try { Math.addExact(mediaSequence, skippedSegmentCount) }
                    catch (_: ArithmeticException) { throw IllegalArgumentException("HLS media sequence is too large.") }
                }
                line.startsWith("#EXT-X-SKIP:", true) -> {
                    require(!hasSkipTag) { "HLS delta playlist contains multiple EXT-X-SKIP tags." }
                    skippedSegmentCount = parseAttributes(line.substringAfter(':'))["SKIPPED-SEGMENTS"]?.toLongOrNull()
                        ?: throw IllegalArgumentException("HLS delta playlist has an invalid skipped-segment count.")
                    require(skippedSegmentCount >= 0L) { "HLS delta playlist has an invalid skipped-segment count." }
                    hasSkipTag = true
                    nextSequence = try { Math.addExact(mediaSequence, skippedSegmentCount) }
                    catch (_: ArithmeticException) { throw IllegalArgumentException("HLS media sequence is too large.") }
                    require(skippedSegmentCount == 0L || previousSnapshot != null) {
                        "This HLS delta update needs a previous playlist snapshot to recover its encryption, map, and byte-range state."
                    }
                    if (skippedSegmentCount > 0L) {
                        val prior = requireNotNull(previousSnapshot)
                        val inherited = prior.segments.firstOrNull { it.sequence == nextSequence }
                            ?: throw IllegalArgumentException(
                                "This HLS delta update no longer overlaps the previous playlist, so its media state can't be recovered safely.",
                            )
                        if (!hasKeyTag) {
                            keyUrl = inherited.keyUrl
                            explicitIv = inherited.explicitIv?.copyOf()
                        }
                        if (!hasMapTag) initializationResource = inherited.initializationResource
                        if (!hasDiscontinuitySequenceTag) discontinuitySequence = inherited.discontinuitySequence
                        if (nextProgramDateTimeMs == null) nextProgramDateTimeMs = inherited.programDateTimeMs
                        prior.segments.asSequence()
                            .filter { it.sequence < nextSequence }
                            .sortedBy { it.sequence }
                            .forEach { segment ->
                                segment.initializationResource?.let { init ->
                                    if (init.rangeStart != null && init.rangeLength != null) {
                                        rangeEndsByUrl[init.url] = try { Math.addExact(init.rangeStart, init.rangeLength) }
                                        catch (_: ArithmeticException) { throw IllegalArgumentException("HLS initialization byte range is too large.") }
                                    }
                                }
                                val rangeStart = segment.rangeStart
                                val rangeLength = segment.rangeLength
                                if (rangeStart != null && rangeLength != null) {
                                    rangeEndsByUrl[segment.url] = try { Math.addExact(rangeStart, rangeLength) }
                                    catch (_: ArithmeticException) { throw IllegalArgumentException("HLS byte range is too large.") }
                                }
                            }
                    }
                }
                line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:", true) -> {
                    hasDiscontinuitySequenceTag = true
                    discontinuitySequence = line.substringAfter(':').toLongOrNull()
                        ?: throw IllegalArgumentException("Invalid HLS discontinuity sequence.")
                    require(discontinuitySequence >= 0L) { "Invalid HLS discontinuity sequence." }
                }
                line.equals("#EXT-X-DISCONTINUITY", true) -> {
                    require(discontinuitySequence < Long.MAX_VALUE) { "HLS discontinuity sequence is too large." }
                    discontinuitySequence++
                }
                line.startsWith("#EXT-X-SESSION-KEY:", true) -> {
                    hasKeyTag = true
                    val attributes = parseAttributes(line.substringAfter(':'))
                    if (keyUrl == null) {
                        keyUrl = attributes["URI"]?.let { resolve(baseUrl, it) }
                        explicitIv = attributes["IV"]?.let(::parseIv)
                    }
                }
                line.startsWith("#EXT-X-KEY:", true) -> {
                    hasKeyTag = true
                    val attributes = parseAttributes(line.substringAfter(':'))
                    when (attributes["METHOD"]?.uppercase()) {
                        "NONE" -> { keyUrl = null; explicitIv = null }
                        else -> {
                            keyUrl = attributes["URI"]?.let { resolve(baseUrl, it) }
                            explicitIv = attributes["IV"]?.let(::parseIv)
                        }
                    }
                }
                line.startsWith("#EXT-X-TARGETDURATION:", true) -> {
                    val duration = line.substringAfter(':').toDoubleOrNull()
                    require(duration != null && duration.isFinite() && duration > 0.0) {
                        "Invalid HLS target duration"
                    }
                    targetDuration = duration
                }
                line.startsWith("#EXT-X-PLAYLIST-TYPE:", true) -> {
                    playlistType = line.substringAfter(':').uppercase()
                    require(playlistType == "EVENT" || playlistType == "VOD") { "Invalid HLS playlist type" }
                }
                line.startsWith("#EXT-X-PROGRAM-DATE-TIME:", true) -> {
                    val date = runCatching { Instant.parse(line.substringAfter(':').trim()) }.getOrNull()
                        ?: throw IllegalArgumentException("Live HLS program date-time is invalid.")
                    nextProgramDateTimeMs = date.toEpochMilli().toDouble()
                }
                line.startsWith("#EXTINF:", true) -> {
                    require(pendingDuration == null) { "HLS playlist has consecutive EXTINF tags" }
                    val duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull()
                    require(duration != null && duration.isFinite() && duration > 0.0) {
                        "Invalid HLS segment duration"
                    }
                    pendingDuration = duration
                }
                line.startsWith("#EXT-X-MAP:", true) -> {
                    hasMapTag = true
                    val attributes = parseAttributes(line.substringAfter(':'))
                    val url = attributes["URI"]?.let { resolve(baseUrl, it) }
                        ?: throw IllegalArgumentException("HLS initialization map URI is missing.")
                    val byteRange = attributes["BYTERANGE"]?.let { parseRange(it, url, rangeEndsByUrl) }
                    if (keyUrl != null) require(explicitIv != null) {
                        "Encrypted HLS initialization maps require an explicit IV."
                    }
                    require(keyUrl == null || byteRange == null || byteRange.second % 16L == 0L) {
                        "Encrypted live HLS initialization byte ranges must contain complete AES blocks."
                    }
                    initializationResource = MediaResource(
                        url, byteRange?.first, byteRange?.second, keyUrl, explicitIv?.copyOf(),
                    )
                }
                line.startsWith("#EXT-X-PART:", true) -> {
                    // Parts are not written as complete segments. Track the advertised parent
                    // sequence so stopping before EXTINF arrives yields Partial status.
                    highestAdvertisedSequence = maxOf(highestAdvertisedSequence ?: nextSequence, nextSequence)
                }
                line.startsWith("#EXT-X-BYTERANGE:", true) -> {
                    require(pendingRange == null) { "Live HLS playlist has multiple pending byte ranges." }
                    pendingRange = line.substringAfter(':')
                }
                line.equals("#EXT-X-GAP", true) -> {
                    require(!pendingGap) { "Live HLS playlist has repeated GAP markers." }
                    pendingGap = true
                }
                line.equals("#EXT-X-ENDLIST", true) -> hasEndList = true
                !line.startsWith('#') -> {
                    val duration = pendingDuration
                        ?: throw IllegalArgumentException("HLS media segment is missing its EXTINF duration")
                    val url = resolve(baseUrl, line)
                    val path = URI(url).path.orEmpty().lowercase()
                    val range = pendingRange?.let { parseRange(it, url, rangeEndsByUrl) }
                    require(keyUrl == null || range == null || range.second % 16L == 0L) {
                        "Encrypted HLS byte ranges must contain complete AES blocks."
                    }
                    require(initializationResource != null || path.endsWith(".ts") || path.endsWith(".m2ts")) {
                        "Live HLS fMP4/CMAF segments require an EXT-X-MAP initialization section."
                    }
                    require(segments.size < MAX_SEGMENTS) { "HLS playlist has too many media segments" }
                    segments += HlsLiveSegment(
                        sequence = nextSequence,
                        url = url,
                        durationSeconds = duration,
                        rangeStart = range?.first,
                        rangeLength = range?.second,
                        isGap = pendingGap,
                        programDateTimeMs = nextProgramDateTimeMs,
                        keyUrl = keyUrl,
                        iv = explicitIv?.copyOf() ?: keyUrl?.let { sequenceIv(nextSequence) },
                        explicitIv = explicitIv?.copyOf(),
                        initializationResource = initializationResource,
                        discontinuitySequence = discontinuitySequence,
                    )
                    highestAdvertisedSequence = maxOf(highestAdvertisedSequence ?: nextSequence, nextSequence)
                    nextProgramDateTimeMs = nextProgramDateTimeMs?.plus(duration * 1_000.0)
                    pendingDuration = null
                    pendingRange = null
                    pendingGap = false
                    if (nextSequence == Long.MAX_VALUE) throw IllegalArgumentException("HLS media sequence is too large")
                    nextSequence++
                }
            }
        }

        require(pendingDuration == null) { "HLS playlist ends before its segment URL" }
        require(pendingRange == null) { "Live HLS playlist ends with an unused byte range." }
        require(!pendingGap) { "Live HLS playlist ends with an unused GAP marker." }
        require(targetDuration != null) { "Live HLS playlist is missing its target duration." }
        require(hasEndList || hasMediaSequence) {
            "A live HLS playlist must provide EXT-X-MEDIA-SEQUENCE so captured segments can be deduplicated safely."
        }
        require(playlistType != "VOD" || hasEndList) {
            "This HLS VOD playlist is missing #EXT-X-ENDLIST and can't be recorded safely."
        }
        return HlsLivePlaylistSnapshot(
            mediaSequence, targetDuration, playlistType, hasEndList, segments, initializationResource,
            skippedSegmentCount, highestAdvertisedSequence,
        )
    }

    private fun parseAttributes(value: String): Map<String, String> {
        val regex = Regex("([A-Z0-9-]+)=(\\\"[^\\\"]*\\\"|[^,]*)", RegexOption.IGNORE_CASE)
        return regex.findAll(value).associate { match ->
            match.groupValues[1].uppercase() to match.groupValues[2].trim().trim('"')
        }
    }

    private fun parseRange(value: String, url: String, previousEnds: MutableMap<String, Long>): Pair<Long, Long> {
        val match = Regex("^(\\d+)(?:@(\\d+))?$").matchEntire(value.trim())
            ?: throw IllegalArgumentException("Invalid live HLS byte range.")
        val length = match.groupValues[1].toLongOrNull()
            ?: throw IllegalArgumentException("Invalid live HLS byte range.")
        require(length > 0L) { "Invalid live HLS byte range." }
        val explicitStart = match.groupValues[2].takeIf(String::isNotEmpty)?.toLongOrNull()
        val start = explicitStart ?: previousEnds[url]
            ?: throw IllegalArgumentException("Implicit live HLS byte range has no previous range for this resource.")
        val end = try { Math.addExact(start, length) } catch (_: ArithmeticException) {
            throw IllegalArgumentException("Live HLS byte range is too large.")
        }
        previousEnds[url] = end
        return start to length
    }

    private fun mapIdentity(resource: MediaResource): String =
        "${resource.url}|${resource.rangeStart ?: 0L}|${resource.rangeLength ?: 0L}|${resource.keyUrl.orEmpty()}|${resource.iv?.joinToString("") { "%02x".format(it.toInt() and 0xff) }.orEmpty()}"

    private fun parseIv(value: String): ByteArray {
        val hex = value.removePrefix("0x").removePrefix("0X").padStart(32, '0')
        require(hex.length == 32 && hex.all { it.digitToIntOrNull(16) != null }) { "Invalid HLS AES IV." }
        return ByteArray(16) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private fun sequenceIv(sequence: Long): ByteArray = ByteArray(16).also { bytes ->
        var value = sequence
        for (index in bytes.indices.reversed()) {
            bytes[index] = (value and 0xff).toByte()
            value = value ushr 8
        }
    }

    private fun resolve(baseUrl: String, reference: String): String {
        val resolved = if (reference.startsWith("//")) {
            val baseUri = runCatching { URI(baseUrl) }.getOrNull()
            "${baseUri?.scheme ?: "https"}:$reference"
        } else {
            reference
        }
        val baseUri = runCatching { URI(baseUrl) }.getOrNull() ?: URI("https://invalid.invalid")
        val uri = runCatching { baseUri.resolve(URI(resolved)) }.getOrElse { URI(resolved) }
        return uri.toString().ifBlank { reference }
    }
}

internal object HlsLivePlaylistPairing {
    private const val MAX_START_DIFFERENCE_MS = 500.0
    private const val MAX_DURATION_DIFFERENCE_SECONDS = 0.75

    fun pair(
        video: HlsLivePlaylistSnapshot,
        audio: HlsLivePlaylistSnapshot,
    ): List<Pair<HlsLiveSegment, HlsLiveSegment>> {
        require(video.segments.all { it.programDateTimeMs != null } && audio.segments.all { it.programDateTimeMs != null }) {
            "Separate live HLS audio needs PROGRAM-DATE-TIME tags on both playlists for safe synchronization."
        }
        val unusedAudio = audio.segments.toMutableList()
        val pairs = video.segments.mapNotNull { videoSegment ->
            val videoStart = videoSegment.programDateTimeMs ?: return@mapNotNull null
            val match = unusedAudio.minByOrNull { candidate ->
                kotlin.math.abs((candidate.programDateTimeMs ?: Double.POSITIVE_INFINITY) - videoStart)
            }?.takeIf { candidate ->
                kotlin.math.abs((candidate.programDateTimeMs ?: Double.POSITIVE_INFINITY) - videoStart) <= MAX_START_DIFFERENCE_MS &&
                    kotlin.math.abs(candidate.durationSeconds - videoSegment.durationSeconds) <= MAX_DURATION_DIFFERENCE_SECONDS
            }
            match?.also { unusedAudio.remove(it) }?.let { videoSegment to it }
        }
        pairs.forEach { (videoSegment, audioSegment) ->
            require(kotlin.math.abs(videoSegment.durationSeconds - audioSegment.durationSeconds) <= MAX_DURATION_DIFFERENCE_SECONDS) {
                "Live HLS audio and video segment timelines differ too much to mux safely."
            }
        }
        return pairs
    }
}

/** Stateful sequence filtering shared by recording and behavioral tests. */
internal class HlsLivePlaylistCursor(lastSequence: Long? = null) {
    var lastCapturedSequence: Long? = lastSequence
        private set

    fun update(snapshot: HlsLivePlaylistSnapshot): HlsLivePlaylistUpdate {
        val segments = snapshot.segments
        require(segments.zipWithNext().all { (left, right) -> right.sequence == left.sequence + 1L }) {
            "HLS playlist has inconsistent media sequence numbering."
        }
        val last = lastCapturedSequence
        if (segments.isEmpty()) {
            val nextAvailable = try { Math.addExact(snapshot.mediaSequence, snapshot.skippedSegmentCount) }
            catch (_: ArithmeticException) { throw IllegalArgumentException("HLS media sequence is too large.") }
            val missed = if (last == null) snapshot.skippedSegmentCount
                else if (last < Long.MAX_VALUE && nextAvailable > last + 1L) nextAvailable - last - 1L else 0L
            return HlsLivePlaylistUpdate(emptyList(), missed)
        }
        val first = segments.first().sequence
        if (last != null && segments.last().sequence < last) {
            throw IllegalArgumentException("HLS media sequence reset without a discontinuity; recording stopped to avoid corrupt output.")
        }
        val missed = if (last == null) snapshot.skippedSegmentCount
            else if (last < Long.MAX_VALUE && first > last + 1L) first - last - 1L else 0L
        val newSegments = segments.filter { last == null || it.sequence > last }
        if (newSegments.isNotEmpty()) lastCapturedSequence = newSegments.last().sequence
        return HlsLivePlaylistUpdate(newSegments, missed)
    }
}

/** Persists committed live segments by sequence and drops only uncommitted crash leftovers. */
internal object HlsLiveSegmentStore {
    fun committed(tempFile: File, requireAudioPair: Boolean = false): List<Pair<Long, File>> {
        val parent = tempFile.parentFile ?: return emptyList()
        val prefix = tempFile.name + ".live."
        val files = parent.listFiles().orEmpty()
        val paired = files.mapNotNull { marker ->
            if (!marker.name.startsWith(prefix) || !marker.name.endsWith(".complete")) return@mapNotNull null
            val sequence = marker.name.removePrefix(prefix).removeSuffix(".complete").toLongOrNull()
                ?: return@mapNotNull null
            val video = File(parent, "${prefix}${sequence}.video.seg")
            val audio = File(parent, "${prefix}${sequence}.audio.seg")
            if (!video.isFile || video.length() <= 0L || (requireAudioPair && (!audio.isFile || audio.length() <= 0L))) {
                return@mapNotNull null
            }
            sequence to video
        }
        if (paired.isNotEmpty() || requireAudioPair) return paired.sortedBy { it.first }
        val legacy = files.mapNotNull { file ->
            if (!file.name.startsWith(prefix) || !file.name.endsWith(".ts")) return@mapNotNull null
            val sequence = file.name.removePrefix(prefix).removeSuffix(".ts").toLongOrNull() ?: return@mapNotNull null
            sequence to file
        }
        return (paired + legacy).sortedBy { it.first }
    }

    fun lastHandledSequence(tempFile: File): Long? {
        val parent = tempFile.parentFile ?: return null
        val prefix = tempFile.name + ".live."
        return parent.listFiles().orEmpty().mapNotNull { file ->
            if (!file.name.startsWith(prefix)) return@mapNotNull null
            val suffix = when {
                file.name.endsWith(".complete") -> ".complete"
                file.name.endsWith(".gap") -> ".gap"
                file.name.endsWith(".ts") -> ".ts"
                else -> return@mapNotNull null
            }
            file.name.removePrefix(prefix).removeSuffix(suffix).toLongOrNull()
        }.maxOrNull()
    }

    fun discardIncomplete(tempFile: File, requireAudioPair: Boolean = false) {
        val parent = tempFile.parentFile ?: return
        val prefix = tempFile.name + ".live."
        val files = parent.listFiles().orEmpty().filter { it.name.startsWith(prefix) }
        files.filter { it.name.endsWith(".part") }.forEach { it.delete() }
        val markedSequences = files.filter { it.name.endsWith(".complete") }
            .mapNotNull { it.name.removePrefix(prefix).removeSuffix(".complete").toLongOrNull() }.toSet()
        files.mapNotNull { file ->
            Regex("^${Regex.escape(prefix)}(\\d+)\\.(?:video|audio)\\.seg$").matchEntire(file.name)
                ?.groupValues?.get(1)?.toLongOrNull()?.let { it to file }
        }.forEach { (sequence, file) ->
            val video = File(parent, "${prefix}${sequence}.video.seg")
            val audio = File(parent, "${prefix}${sequence}.audio.seg")
            val pairedAndComplete = sequence in markedSequences && video.isFile && video.length() > 0L &&
                (!requireAudioPair || (audio.isFile && audio.length() > 0L))
            if (!pairedAndComplete) {
                video.delete()
                audio.delete()
                File(parent, "${prefix}${sequence}.complete").delete()
            }
        }
        files.filter { it.name.endsWith(".complete") }.forEach { marker ->
            val sequence = marker.name.removePrefix(prefix).removeSuffix(".complete").toLongOrNull() ?: return@forEach
            val video = File(parent, "${prefix}${sequence}.video.seg")
            val audio = File(parent, "${prefix}${sequence}.audio.seg")
            if (!video.isFile || video.length() <= 0L || (requireAudioPair && (!audio.isFile || audio.length() <= 0L))) {
                marker.delete()
            }
        }
    }
}
