package com.aroet.espium.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsLivePlaylistTest {
    private val base = "https://cdn.example.test/live/index.m3u8"

    @Test
    fun parsesEventAndLiveSnapshotsWithoutTreatingThemAsVOD() {
        val snapshot = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:42
                #EXT-X-PLAYLIST-TYPE:EVENT
                #EXT-X-KEY:METHOD=NONE
                #EXTINF:5.8,
                seg42.ts
                #EXTINF:6.0,
                seg43.ts
            """.trimIndent(), base,
        )
        assertEquals(42L, snapshot.mediaSequence)
        assertEquals("EVENT", snapshot.playlistType)
        assertEquals(6.0, snapshot.targetDurationSeconds, 0.0)
        assertEquals(listOf(42L, 43L), snapshot.segments.map { it.sequence })
        assertTrue(!snapshot.hasEndList)
    }

    @Test
    fun slidingWindowPreventsDuplicateSegmentsAndReportsLostWindowItems() {
        val cursor = HlsLivePlaylistCursor()
        val first = HlsLivePlaylistParser.parse(playlist(100, "a", "b", "c"), base)
        assertEquals(listOf(100L, 101L, 102L), cursor.update(first).newSegments.map { it.sequence })

        val overlap = HlsLivePlaylistParser.parse(playlist(101, "b", "c", "d"), base)
        val overlapUpdate = cursor.update(overlap)
        assertEquals(listOf(103L), overlapUpdate.newSegments.map { it.sequence })
        assertEquals(0L, overlapUpdate.missedSequenceCount)

        val skipped = HlsLivePlaylistParser.parse(playlist(106, "g", "h"), base)
        val skippedUpdate = cursor.update(skipped)
        assertEquals(listOf(106L, 107L), skippedUpdate.newSegments.map { it.sequence })
        assertEquals(2L, skippedUpdate.missedSequenceCount)
    }

    @Test
    fun parsesLowLatencyHintsEncryptedSegmentsAndDiscontinuities() {
        val endedEvent = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-PLAYLIST-TYPE:EVENT
            #EXTINF:6,
            final.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertTrue(HlsLivePlaylistParser.parse(endedEvent, base).hasEndList)

        val snapshot = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:48
                #EXT-X-DISCONTINUITY-SEQUENCE:4
                #EXT-X-PART-INF:PART-TARGET=0.2
                #EXT-X-PART:DURATION=0.2,URI="partial.m4s",INDEPENDENT=YES
                #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
                #EXTINF:6,
                encrypted.ts
                #EXT-X-DISCONTINUITY
                #EXTINF:6,
                clear.ts
            """.trimIndent(), base,
        )
        assertEquals("https://cdn.example.test/live/key.bin", snapshot.segments[0].keyUrl)
        assertEquals(48L, snapshot.segments[0].iv?.last()?.toInt()?.and(0xff)?.toLong())
        assertEquals(4L, snapshot.segments[0].discontinuitySequence)
        assertEquals(5L, snapshot.segments[1].discontinuitySequence)
    }

    @Test
    fun advertisesUnfinishedLowLatencyPartsSoAStopIsNotReportedAsComplete() {
        val snapshot = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:2
                #EXT-X-MEDIA-SEQUENCE:501
                #EXT-X-PART-INF:PART-TARGET=0.25
                #EXT-X-PART:DURATION=0.25,URI="part-501.0.m4s",INDEPENDENT=YES
            """.trimIndent(), base,
        )
        assertTrue(snapshot.segments.isEmpty())
        assertEquals(501L, snapshot.highestAdvertisedSequence)
        assertTrue(HlsLivePlaylistCursor().update(snapshot).newSegments.isEmpty())
    }

    @Test
    fun deltaPlaylistSkipsAreReflectedInSequenceAndPartialOutcome() {
        val previous = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXT-X-KEY:METHOD=AES-128,URI="rotating-key.bin"
                #EXTINF:6,
                old-100.ts
                #EXTINF:6,
                old-101.ts
                #EXTINF:6,
                old-102.ts
            """.trimIndent(), base,
        )
        val delta = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:100
                #EXT-X-SKIP:SKIPPED-SEGMENTS=2
                #EXTINF:6,
                current.ts
            """.trimIndent(), base, previous,
        )
        assertEquals(102L, delta.segments.single().sequence)
        assertEquals("https://cdn.example.test/live/rotating-key.bin", delta.segments.single().keyUrl)
        assertEquals(102L, delta.segments.single().iv?.last()?.toInt()?.and(0xff)?.toLong())
        assertEquals(2L, delta.skippedSegmentCount)
        assertEquals(2L, HlsLivePlaylistCursor().update(delta).missedSequenceCount)
    }

    @Test
    fun deltaPlaylistRestoresInheritedInitializationMapAndImplicitByteRangeOffset() {
        val previous = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:4
                #EXT-X-MEDIA-SEQUENCE:10
                #EXT-X-MAP:URI="media.mp4",BYTERANGE="24@0"
                #EXTINF:4,
                #EXT-X-BYTERANGE:188@24
                media.mp4
                #EXTINF:4,
                #EXT-X-BYTERANGE:188
                media.mp4
            """.trimIndent(), base,
        )
        val delta = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:4
                #EXT-X-MEDIA-SEQUENCE:10
                #EXT-X-SKIP:SKIPPED-SEGMENTS=1
                #EXTINF:4,
                #EXT-X-BYTERANGE:188
                media.mp4
            """.trimIndent(), base, previous,
        )

        assertEquals(11L, delta.segments.single().sequence)
        assertEquals(212L, delta.segments.single().rangeStart)
        assertEquals("https://cdn.example.test/live/media.mp4", delta.segments.single().initializationResource?.url)
        assertEquals(24L, delta.segments.single().initializationResource?.rangeLength)
    }

    @Test
    fun parsesCmafInitializationMapAndExplicitOrImplicitLiveByteRanges() {
        val snapshot = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:4
                #EXT-X-MEDIA-SEQUENCE:30
                #EXT-X-MAP:URI="media.mp4",BYTERANGE="24@0"
                #EXTINF:4,
                #EXT-X-BYTERANGE:188@24
                media.mp4
                #EXTINF:4,
                #EXT-X-BYTERANGE:188
                media.mp4
            """.trimIndent(), base,
        )

        assertEquals("https://cdn.example.test/live/media.mp4", snapshot.initializationResource?.url)
        assertEquals(0L, snapshot.initializationResource?.rangeStart)
        assertEquals(24L, snapshot.initializationResource?.rangeLength)
        assertEquals(24L, snapshot.segments[0].rangeStart)
        assertEquals(188L, snapshot.segments[0].rangeLength)
        assertEquals(212L, snapshot.segments[1].rangeStart)
        assertEquals(188L, snapshot.segments[1].rangeLength)
    }

    @Test
    fun gapIsMarkedForSkippingAndChangingInitializationMapsStayWithTheirSegments() {
        val gapped = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:10
                #EXTINF:6,
                available.ts
                #EXTINF:6,
                #EXT-X-GAP
                unavailable.ts
            """.trimIndent(), base,
        )
        assertEquals(false, gapped.segments[0].isGap)
        assertEquals(true, gapped.segments[1].isGap)

        val changingMap = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-MEDIA-SEQUENCE:1
            #EXT-X-MAP:URI="init-a.mp4"
            #EXTINF:4,
            one.m4s
            #EXT-X-MAP:URI="init-b.mp4"
            #EXTINF:4,
            two.m4s
        """.trimIndent()
        val maps = HlsLivePlaylistParser.parse(changingMap, base).segments.map { it.initializationResource?.url }
        assertEquals(
            listOf("https://cdn.example.test/live/init-a.mp4", "https://cdn.example.test/live/init-b.mp4"),
            maps,
        )
    }

    @Test
    fun separateAudioIsMatchedByProgramDateTimeInsteadOfSequenceNumber() {
        val video = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:10
                #EXT-X-PROGRAM-DATE-TIME:2026-11-21T12:00:00Z
                #EXTINF:6,
                video.ts
            """.trimIndent(), base,
        )
        val audio = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:900
                #EXT-X-PROGRAM-DATE-TIME:2026-11-21T12:00:00.200Z
                #EXTINF:6.2,
                audio.ts
            """.trimIndent(), "https://cdn.example.test/live/audio.m3u8",
        )
        val paired = HlsLivePlaylistPairing.pair(video, audio)

        assertEquals(1, paired.size)
        assertEquals(10L, paired.single().first.sequence)
        assertEquals(900L, paired.single().second.sequence)

        val withoutDate = HlsLivePlaylistParser.parse(playlist(10, "video"), base)
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            HlsLivePlaylistPairing.pair(withoutDate, audio)
        }.message.orEmpty().contains("PROGRAM-DATE-TIME"))
    }

    @Test
    fun rejectsSequenceResetSoPreviouslyCapturedMediaIsNotDuplicated() {
        val cursor = HlsLivePlaylistCursor(22)
        val reset = HlsLivePlaylistParser.parse(playlist(1, "one", "two"), base)
        assertThrows(IllegalArgumentException::class.java) { cursor.update(reset) }
    }

    @Test
    fun requiresMediaSequenceForAnOpenEndedPlaylist() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6,
            one.ts
        """.trimIndent()
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            HlsLivePlaylistParser.parse(playlist, base)
        }.message.orEmpty().contains("MEDIA-SEQUENCE"))
    }

    @Test
    fun acceptsAnEmptyLiveWindowSoTheRecorderCanWaitWithoutInventingProgress() {
        val snapshot = HlsLivePlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-TARGETDURATION:6
                #EXT-X-MEDIA-SEQUENCE:88
            """.trimIndent(), base,
        )
        val update = HlsLivePlaylistCursor().update(snapshot)
        assertTrue(update.newSegments.isEmpty())
        assertEquals(0L, update.missedSequenceCount)
    }

    private fun playlist(start: Long, vararg names: String): String = buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-TARGETDURATION:6")
        appendLine("#EXT-X-MEDIA-SEQUENCE:$start")
        names.forEach {
            appendLine("#EXTINF:6,")
            appendLine("$it.ts")
        }
    }.trim()
}
