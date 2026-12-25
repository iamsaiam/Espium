package com.aroet.espium.browser

internal data class DashRepresentation(
    val id: String,
    val label: String,
    val bandwidth: Long,
    val height: Int,
    val isVideo: Boolean,
    val mimeType: String,
    val baseUrl: String,
    val resources: List<MediaResource>,
    val indexResource: MediaResource? = null,
    val periodStartUs: Long = 0L,
    val isDynamic: Boolean = false,
    val codecs: String = "",
    val language: String = "",
    val presentationTimeOffsetUs: Long = 0L,
    val channelCount: Int = 0,
)

internal data class DashRepresentationSelection(
    val video: DashRepresentation,
    val audio: DashRepresentation?,
)

internal object DashLiveResourcePairing {
    private const val START_TOLERANCE_US = 500_000L
    private const val DURATION_TOLERANCE_US = 750_000L

    fun pair(video: List<MediaResource>, audio: List<MediaResource>): List<Pair<MediaResource, MediaResource>> {
        require(video.all { it.sequenceNumber != null && it.presentationTimeUs != null && it.durationUs != null } &&
            audio.all { it.sequenceNumber != null && it.presentationTimeUs != null && it.durationUs != null }) {
            "Live DASH audio and video indexes don't expose enough timing data for safe synchronization."
        }
        require((video + audio).all { (it.presentationTimeUs ?: -1L) >= 0L && (it.durationUs ?: 0L) > 0L }) {
            "Live DASH audio and video indexes contain invalid segment timestamps or durations."
        }
        val unusedAudio = audio.toMutableList()
        return video.mapNotNull { videoSegment ->
            val start = videoSegment.presentationTimeUs ?: return@mapNotNull null
            val candidate = unusedAudio.minByOrNull {
                timestampDistance(it.presentationTimeUs ?: Long.MAX_VALUE, start)
            }?.takeIf {
                timestampDistance(it.presentationTimeUs ?: Long.MAX_VALUE, start) <= START_TOLERANCE_US &&
                    timestampDistance(it.durationUs ?: Long.MAX_VALUE, videoSegment.durationUs ?: 0L) <= DURATION_TOLERANCE_US
            }
            candidate?.also { unusedAudio.remove(it) }?.let { videoSegment to it }
        }
    }

    private fun timestampDistance(left: Long, right: Long): Long = try {
        val difference = Math.subtractExact(left, right)
        if (difference == Long.MIN_VALUE) Long.MAX_VALUE else kotlin.math.abs(difference)
    } catch (_: ArithmeticException) {
        Long.MAX_VALUE
    }
}

internal data class DashLiveSegmentUpdate(
    val newResources: List<MediaResource>,
    val missedSequenceCount: Long,
)

internal class DashLiveSegmentCursor(lastSequence: Long? = null) {
    var lastSequence: Long? = lastSequence
        private set

    fun update(available: List<MediaResource>): DashLiveSegmentUpdate {
        val ordered = available.sortedBy { it.sequenceNumber ?: Long.MAX_VALUE }
        require(ordered.all { it.sequenceNumber != null }) { "Live DASH segment numbering changed unexpectedly." }
        if (ordered.isEmpty()) return DashLiveSegmentUpdate(emptyList(), 0L)
        val timestampKeys = ordered.all { resource ->
            val start = resource.presentationTimeUs
            val duration = resource.durationUs
            start != null && duration != null && duration > 0L &&
                runCatching { Math.addExact(start, duration) }.getOrNull() == resource.sequenceNumber
        }
        if (timestampKeys) {
            require(ordered.zipWithNext().all { (left, right) ->
                left.sequenceNumber!! < right.sequenceNumber!! &&
                    left.sequenceNumber <= right.presentationTimeUs!!
            }) { "Live DASH segment timestamps overlap or reset unexpectedly." }
            val last = lastSequence
            if (last != null && ordered.last().sequenceNumber!! <= last) {
                return DashLiveSegmentUpdate(emptyList(), 0L)
            }
            val firstNew = ordered.firstOrNull { last == null || it.sequenceNumber!! > last }
            val missed = if (last != null && firstNew != null && firstNew.presentationTimeUs!! > last) {
                val durations = ordered.mapNotNull { it.durationUs }.filter { it > 0L }
                val typicalDuration = durations.sorted().getOrNull(durations.size / 2) ?: firstNew.durationUs!!
                ((firstNew.presentationTimeUs - last) / typicalDuration).coerceAtLeast(1L)
            } else 0L
            val newResources = ordered.filter { last == null || it.sequenceNumber!! > last }
            if (newResources.isNotEmpty()) lastSequence = newResources.last().sequenceNumber
            return DashLiveSegmentUpdate(newResources, missed)
        }
        require(ordered.zipWithNext().all { (left, right) ->
            left.sequenceNumber != Long.MAX_VALUE && right.sequenceNumber!! == left.sequenceNumber!! + 1L
        }) { "Live DASH segment numbering changed unexpectedly." }
        val last = lastSequence
        if (last != null && ordered.last().sequenceNumber!! < last) {
            throw IllegalArgumentException(
                "Live DASH segment numbering reset without a new Period; recording stopped to avoid duplicate or corrupt media.",
            )
        }
        val firstSequence = ordered.first().sequenceNumber!!
        val missed = if (last != null && last < Long.MAX_VALUE && firstSequence > last + 1L) {
            firstSequence - last - 1L
        } else 0L
        val newResources = ordered.filter { last == null || it.sequenceNumber!! > last }
        if (newResources.isNotEmpty()) lastSequence = newResources.last().sequenceNumber
        return DashLiveSegmentUpdate(newResources, missed)
    }
}

internal fun selectDashRepresentations(
    videoRepresentations: List<DashRepresentation>,
    audioRepresentations: List<DashRepresentation>,
    videoId: String,
    audioId: String?,
): DashRepresentationSelection {
    val matchingVideo = videoRepresentations.filter { it.id == videoId }
    require(matchingVideo.size == 1) {
        if (matchingVideo.isEmpty()) "Selected DASH video quality is no longer available"
        else "Selected DASH video representation ID is ambiguous in this Period."
    }
    val video = matchingVideo.single()
    val audio = audioId?.takeIf(String::isNotBlank)?.let { id ->
        val matchingAudio = audioRepresentations.filter { it.id == id }
        require(matchingAudio.size == 1) {
            if (matchingAudio.isEmpty()) "Selected DASH audio quality is no longer available"
            else "Selected DASH audio representation ID is ambiguous in this Period."
        }
        matchingAudio.single()
    }
    return DashRepresentationSelection(video, audio)
}

/** Keeps a selected quality across MPD Periods even when the server changes representation IDs. */
internal fun selectDashRepresentationForPeriod(
    representations: List<DashRepresentation>,
    selectedId: String,
    selectedReference: DashRepresentation,
): DashRepresentation {
    val exact = representations.filter { it.id == selectedId }
    if (exact.size == 1) return exact.single()
    require(exact.isEmpty()) { "DASH has ambiguous representation IDs in a Period." }
    val compatible = representations.filter {
        it.isVideo == selectedReference.isVideo && it.mimeType == selectedReference.mimeType &&
            (selectedReference.codecs.isBlank() || it.codecs.isBlank() || it.codecs == selectedReference.codecs) &&
            (selectedReference.language.isBlank() || it.language.isBlank() || it.language == selectedReference.language) &&
            (selectedReference.channelCount <= 0 || it.channelCount <= 0 || it.channelCount == selectedReference.channelCount)
    }
    require(compatible.isNotEmpty()) {
        "The selected DASH quality has no compatible representation in a later Period."
    }
    return compatible.minWithOrNull(
        compareBy<DashRepresentation> {
            kotlin.math.abs(it.height.toLong() - selectedReference.height.toLong())
        }.thenBy {
            kotlin.math.abs(it.bandwidth - selectedReference.bandwidth)
        },
    )!!
}
