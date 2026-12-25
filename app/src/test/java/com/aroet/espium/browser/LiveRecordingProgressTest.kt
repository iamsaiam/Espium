package com.aroet.espium.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.aroet.espium.data.DownloadStatus

class LiveRecordingProgressTest {
    @Test
    fun intentionalStopIsCompleteOnlyWhenLatestAdvertisedSequenceWasCommitted() {
        assertNull(liveRecordingTailError(null, 24L, 24L, "HLS"))
        assertNull(liveRecordingTailError(null, 24L, 25L, "DASH"))
        assertEquals(
            "One or more advertised live HLS segments weren't saved before recording stopped.",
            liveRecordingTailError(null, 24L, 23L, "HLS"),
        )
        assertEquals(
            "One or more advertised live DASH segments weren't saved before recording stopped.",
            liveRecordingTailError(null, 24L, null, "DASH"),
        )
    }

    @Test
    fun earlierNetworkOrSourceLossReasonIsPreserved() {
        assertEquals(
            "The playlist window expired.",
            liveRecordingTailError("The playlist window expired.", 24L, 20L, "HLS"),
        )
        assertNull(liveRecordingTailError(null, null, null, "DASH"))
    }

    @Test
    fun safetyLimitProducesPartialOutcomeInsteadOfCompleted() {
        val outcome = liveRecordingOutcome(null, limitReached = true, streamName = "HLS")

        assertEquals(DownloadStatus.PARTIAL, outcome.status)
        assertEquals("The live HLS recording safety limit was reached.", outcome.errorMessage)
        assertEquals(DownloadStatus.COMPLETED, liveRecordingOutcome(null, false, "DASH").status)
    }
}
