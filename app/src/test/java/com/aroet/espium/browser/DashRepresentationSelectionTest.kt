package com.aroet.espium.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DashRepresentationSelectionTest {
    private fun representation(id: String, video: Boolean) = DashRepresentation(
        id = id,
        label = id,
        bandwidth = 1_000_000,
        height = if (video) 1080 else 0,
        isVideo = video,
        mimeType = if (video) "video/mp4" else "audio/mp4",
        baseUrl = "https://cdn.example.test/$id.mp4",
        resources = emptyList(),
    )

    @Test
    fun returnsTheExactVideoAndAudioRepresentationIDsRequested() {
        val video720 = representation("video-720", video = true)
        val video1080 = representation("video-1080", video = true)
        val audioEnglish = representation("audio-en", video = false)
        val audioJapanese = representation("audio-ja", video = false)

        val selected = selectDashRepresentations(
            listOf(video720, video1080),
            listOf(audioEnglish, audioJapanese),
            videoId = "video-720",
            audioId = "audio-ja",
        )

        assertEquals("video-720", selected.video.id)
        assertEquals("audio-ja", selected.audio?.id)
    }

    @Test
    fun rejectsMissingIDsAndAllowsNoSeparateAudioTrack() {
        val video = representation("video-1080", video = true)
        val selected = selectDashRepresentations(listOf(video), emptyList(), "video-1080", null)
        assertNull(selected.audio)
        assertThrows(IllegalArgumentException::class.java) {
            selectDashRepresentations(listOf(video), emptyList(), "removed-video", null)
        }
    }

    @Test
    fun rejectsAmbiguousRepresentationIDsInsteadOfSilentlyChoosingTheFirst() {
        val first = representation("video-1080", video = true)
        val duplicate = first.copy(baseUrl = "https://cdn.example.test/other-video.mp4")

        val error = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            selectDashRepresentations(listOf(first, duplicate), emptyList(), "video-1080", null)
        }

        org.junit.Assert.assertTrue(error.message.orEmpty().contains("ambiguous"))
    }

    @Test
    fun pairsLiveAudioAndVideoByPresentationTimeAndTracksExpiredWindows() {
        fun resource(sequence: Long, timeUs: Long, url: String) = MediaResource(
            url = url,
            sequenceNumber = sequence,
            presentationTimeUs = timeUs,
            durationUs = 2_000_000L,
        )
        val video = listOf(resource(100, 0, "video-100"), resource(101, 2_000_000, "video-101"))
        val audio = listOf(resource(800, 0, "audio-800"), resource(801, 2_000_000, "audio-801"))

        val pairs = DashLiveResourcePairing.pair(video, audio)
        assertEquals(listOf(100L to 800L, 101L to 801L), pairs.map { it.first.sequenceNumber!! to it.second.sequenceNumber!! })

        val cursor = DashLiveSegmentCursor(100)
        val update = cursor.update(listOf(resource(103, 6_000_000, "video-103"), resource(104, 8_000_000, "video-104")))
        assertEquals(2L, update.missedSequenceCount)
        assertEquals(listOf(103L, 104L), update.newResources.map { it.sequenceNumber })
        assertEquals(104L, cursor.lastSequence)
    }

    @Test
    fun rejectsLiveSegmentNumberResetWithoutANewPeriod() {
        val cursor = DashLiveSegmentCursor(105)
        val reset = listOf(
            MediaResource("segment-1", sequenceNumber = 1, presentationTimeUs = 0, durationUs = 2_000_000),
            MediaResource("segment-2", sequenceNumber = 2, presentationTimeUs = 2_000_000, durationUs = 2_000_000),
        )

        val error = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            cursor.update(reset)
        }

        org.junit.Assert.assertTrue(error.message.orEmpty().contains("reset"))
    }

    @Test
    fun acceptsStablePresentationTimeKeysAcrossDynamicPeriodsAndReportsMissingWindowTime() {
        fun timed(startUs: Long) = MediaResource(
            url = "segment-$startUs.m4s",
            sequenceNumber = startUs + 2_000_000L,
            presentationTimeUs = startUs,
            durationUs = 2_000_000L,
        )
        val cursor = DashLiveSegmentCursor(4_000_000L)
        val update = cursor.update(listOf(timed(8_000_000L), timed(10_000_000L)))
        assertEquals(2L, update.missedSequenceCount)
        assertEquals(listOf(10_000_000L, 12_000_000L), update.newResources.map { it.sequenceNumber })
        assertEquals(12_000_000L, cursor.lastSequence)
    }

    @Test
    fun carriesTheSelectedQualityAcrossPeriodsWhenRepresentationIdChanges() {
        val selected = representation("video-main", video = true).copy(height = 720, bandwidth = 2_500_000)
        val nextPeriod = listOf(
            representation("video-low", video = true).copy(height = 360, bandwidth = 800_000),
            representation("video-next-id", video = true).copy(height = 720, bandwidth = 2_600_000),
            representation("video-high", video = true).copy(height = 1080, bandwidth = 5_000_000),
        )
        assertEquals(
            "video-next-id",
            selectDashRepresentationForPeriod(nextPeriod, "video-main", selected).id,
        )
    }
}
