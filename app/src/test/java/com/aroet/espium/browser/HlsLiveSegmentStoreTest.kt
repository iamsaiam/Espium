package com.aroet.espium.browser

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsLiveSegmentStoreTest {
    @Test
    fun crashRecoveryRemovesOnlyUncommittedSegmentsAndKeepsSequenceFiles() {
        val directory = Files.createTempDirectory("espium-live-store").toFile()
        val tempFile = directory.resolve("recording.hls")
        val committed = directory.resolve("recording.hls.live.41.ts").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val interrupted = directory.resolve("recording.hls.live.42.ts.part").apply { writeBytes(byteArrayOf(4, 5)) }
        val unrelated = directory.resolve("other.hls.live.43.ts.part").apply { writeBytes(byteArrayOf(6)) }
        try {
            HlsLiveSegmentStore.discardIncomplete(tempFile)

            assertTrue(committed.isFile)
            assertFalse(interrupted.exists())
            assertTrue(unrelated.isFile)
            assertEquals(listOf(41L), HlsLiveSegmentStore.committed(tempFile).map { it.first })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun pairedRecordingRecoveryKeepsOnlyFullyCommittedAudioVideoPairs() {
        val directory = Files.createTempDirectory("espium-live-pairs").toFile()
        val tempFile = directory.resolve("recording.hls")
        val video = directory.resolve("recording.hls.live.51.video.seg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val audio = directory.resolve("recording.hls.live.51.audio.seg").apply { writeBytes(byteArrayOf(4, 5)) }
        val complete = directory.resolve("recording.hls.live.51.complete").apply { writeText("complete") }
        val interruptedVideo = directory.resolve("recording.hls.live.52.video.seg").apply { writeBytes(byteArrayOf(6)) }
        val interruptedAudio = directory.resolve("recording.hls.live.52.audio.seg.part").apply { writeBytes(byteArrayOf(7)) }
        try {
            HlsLiveSegmentStore.discardIncomplete(tempFile, requireAudioPair = true)

            assertTrue(video.isFile)
            assertTrue(audio.isFile)
            assertTrue(complete.isFile)
            assertFalse(interruptedVideo.exists())
            assertFalse(interruptedAudio.exists())
            assertEquals(listOf(51L), HlsLiveSegmentStore.committed(tempFile, requireAudioPair = true).map { it.first })
            assertEquals(51L, HlsLiveSegmentStore.lastHandledSequence(tempFile))
        } finally {
            directory.deleteRecursively()
        }
    }
}
