package com.aroet.espium.download

/** Timing metadata needed to place one HLS media segment on the output presentation timeline. */
internal data class HlsSegmentTiming(
    val durationUs: Long?,
    val programDateTimeMs: Double?,
)

/** Half-open output interval assigned to each segment in a track. */
internal data class HlsTrackTimeline(
    val startTimesUs: List<Long>,
    val endTimesUs: List<Long>,
)

/**
 * Builds non-overlapping segment intervals from EXTINF durations and, when available, a
 * playlist-wide PROGRAM-DATE-TIME origin. Segment timestamps are clipped to these intervals
 * during muxing; later segment timestamps are never shifted to compensate for earlier samples.
 */
internal fun planHlsSegmentTimeline(
    segments: List<HlsSegmentTiming>,
    programDateOriginMs: Double? = null,
): HlsTrackTimeline {
    require(programDateOriginMs == null || programDateOriginMs.isFinite()) {
        "HLS program date-time origin is invalid."
    }
    val durationsUs = segments.map { segment ->
        segment.durationUs?.takeIf { it > 0L }
            ?: throw IllegalArgumentException("HLS segment is missing a valid duration.")
    }

    var accumulatedTimelineUs = 0L
    var previousStartUs = -1L
    val startsUs = segments.mapIndexed { index, segment ->
        val programDateStartUs = programDateOriginMs?.let { origin ->
            segment.programDateTimeMs?.let { programDate ->
                val relativeUs = (programDate - origin) * 1_000.0
                require(relativeUs.isFinite() && relativeUs >= 0.0 && relativeUs < Long.MAX_VALUE.toDouble()) {
                    "HLS playlist program date-time timeline is invalid."
                }
                relativeUs.toLong()
            }
        }
        val startUs = programDateStartUs ?: accumulatedTimelineUs
        require(startUs >= previousStartUs) { "HLS playlist timestamps move backwards." }
        previousStartUs = startUs
        accumulatedTimelineUs = try {
            maxOf(accumulatedTimelineUs, Math.addExact(startUs, durationsUs[index]))
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("HLS playlist timeline is too long.")
        }
        startUs
    }

    val endsUs = startsUs.mapIndexed { index, startUs ->
        val declaredEndUs = try {
            Math.addExact(startUs, durationsUs[index])
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("HLS playlist timeline is too long.")
        }
        val nextStartUs = startsUs.getOrNull(index + 1)
        minOf(declaredEndUs, nextStartUs ?: declaredEndUs).also { endUs ->
            require(endUs > startUs) { "HLS segment has no positive presentation interval." }
        }
    }

    return HlsTrackTimeline(startsUs, endsUs)
}
