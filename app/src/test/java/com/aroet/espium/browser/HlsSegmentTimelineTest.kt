package com.aroet.espium.browser

import com.aroet.espium.download.HlsSegmentTiming
import com.aroet.espium.download.planHlsSegmentTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HlsSegmentTimelineTest {
    @Test
    fun extinfDurationsCreateAdjacentIntervalsWithoutDriftingTheFollowingSegments() {
        val timeline = planHlsSegmentTimeline(
            listOf(
                HlsSegmentTiming(2_001_000L, null),
                HlsSegmentTiming(2_002_000L, null),
                HlsSegmentTiming(1_000_000L, null),
            ),
        )

        assertEquals(listOf(0L, 2_001_000L, 4_003_000L), timeline.startTimesUs)
        assertEquals(listOf(2_001_000L, 4_003_000L, 5_003_000L), timeline.endTimesUs)
    }

    @Test
    fun programDateTimeOverlapIsCappedAtTheNextSegmentStartAndGapsRemainVisible() {
        val timeline = planHlsSegmentTimeline(
            listOf(
                HlsSegmentTiming(6_000_000L, 10_000.0),
                HlsSegmentTiming(2_000_000L, 15_000.0),
                HlsSegmentTiming(2_000_000L, 25_000.0),
            ),
            programDateOriginMs = 10_000.0,
        )

        assertEquals(listOf(0L, 5_000_000L, 15_000_000L), timeline.startTimesUs)
        assertEquals(listOf(5_000_000L, 7_000_000L, 17_000_000L), timeline.endTimesUs)
    }

    @Test
    fun missingProgramDateTimeUsesTheAccumulatedExtinfTimeline() {
        val timeline = planHlsSegmentTimeline(
            listOf(
                HlsSegmentTiming(2_000_000L, 10_000.0),
                HlsSegmentTiming(3_000_000L, null),
                HlsSegmentTiming(1_000_000L, 16_000.0),
            ),
            programDateOriginMs = 10_000.0,
        )

        assertEquals(listOf(0L, 2_000_000L, 6_000_000L), timeline.startTimesUs)
        assertEquals(listOf(2_000_000L, 5_000_000L, 7_000_000L), timeline.endTimesUs)
    }

    @Test
    fun rejectsIntervalsWithNoPresentationTime() {
        assertThrows(IllegalArgumentException::class.java) {
            planHlsSegmentTimeline(
                listOf(
                    HlsSegmentTiming(2_000_000L, 10_000.0),
                    HlsSegmentTiming(2_000_000L, 10_000.0),
                ),
                programDateOriginMs = 10_000.0,
            )
        }
    }

    @Test
    fun rejectsInvalidDurationsAndOverflow() {
        assertThrows(IllegalArgumentException::class.java) {
            planHlsSegmentTimeline(listOf(HlsSegmentTiming(0L, null)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            planHlsSegmentTimeline(listOf(HlsSegmentTiming(Long.MAX_VALUE, null), HlsSegmentTiming(1L, null)))
        }
    }
}
