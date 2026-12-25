package com.aroet.espium.browser

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class HlsPlaylistParserTest {
    private val baseUrl = "https://cdn.example.test/path/playlist.m3u8"

    @Test
    fun marksVODCompleteAndLiveEventIncomplete() {
        val vod = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-PLAYLIST-TYPE:VOD
                #EXTINF:4.0,
                one.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            baseUrl,
        )
        assertFalse(vod.isLiveOrIncomplete)
        assertEquals("VOD", vod.playlistType)
        assertTrue(vod.requireCompleteForDownload().hasEndList)

        val event = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-PLAYLIST-TYPE:EVENT
                #EXTINF:4.0,
                one.ts
            """.trimIndent(),
            baseUrl,
        )
        assertTrue(event.isLiveOrIncomplete)
        val error = assertThrows(IllegalArgumentException::class.java) { event.requireCompleteForDownload() }
        assertTrue(error.message.orEmpty().contains("still in progress"))
    }

    @Test
    fun parsesEncryptedInitializationMapAndKeepsMediaSequenceIVAndOrdering() {
        val playlist = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-MEDIA-SEQUENCE:7
                #EXT-X-KEY:METHOD=AES-128,URI="../keys/key.bin",IV=0x0000000000000000000000000000002A
                #EXT-X-MAP:URI="../media/init.mp4",BYTERANGE="32@0"
                #EXTINF:4.0,
                ../media/first.m4s
                #EXT-X-KEY:METHOD=NONE
                #EXTINF:4.0,
                ../media/second.m4s
                #EXT-X-ENDLIST
            """.trimIndent(),
            baseUrl,
        )

        val init = playlist.initializationResource!!
        assertEquals("https://cdn.example.test/keys/key.bin", init.keyUrl)
        assertEquals("https://cdn.example.test/media/init.mp4", init.url)
        assertEquals(0L, init.rangeStart)
        assertEquals(32L, init.rangeLength)
        val initializationIv = requireNotNull(init.iv)
        assertArrayEquals(ByteArray(15) + byteArrayOf(42), initializationIv)
        assertEquals(
            listOf("https://cdn.example.test/media/first.m4s", "https://cdn.example.test/media/second.m4s"),
            playlist.segments.map { it.url },
        )
        assertEquals(42.toByte(), playlist.segments[0].iv?.last())
        assertNull(playlist.segments[1].keyUrl)
        assertNull(playlist.segments[1].iv)

        val key = ByteArray(16) { it.toByte() }
        val clearInitializationData = "fMP4 init section fixture".toByteArray()
        val encryptor = Cipher.getInstance("AES/CBC/PKCS5Padding")
        encryptor.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(initializationIv))
        val encryptedInitializationData = encryptor.doFinal(clearInitializationData)
        val decryptedInitializationData = HlsAes128.decryptingStream(
            ByteArrayInputStream(encryptedInitializationData),
            key,
            initializationIv,
        ).use { it.readBytes() }
        assertArrayEquals(clearInitializationData, decryptedInitializationData)
    }

    @Test
    fun decryptsOnlyCipherBytesFromAnEncryptedHlsByteRange() {
        val key = ByteArray(16) { (it * 3).toByte() }
        val iv = ByteArray(16) { (it * 7).toByte() }
        val clearSegment = "clear HLS byte-range segment".toByteArray()
        val encryptor = Cipher.getInstance("AES/CBC/PKCS5Padding")
        encryptor.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val cipherRange = encryptor.doFinal(clearSegment)
        val response = ByteArrayInputStream(cipherRange + byteArrayOf(90, 91, 92))
        val bounded = BoundedMediaInputStream(response, cipherRange.size.toLong())

        val decrypted = HlsAes128.decryptingStream(bounded, key, iv).use { it.readBytes() }

        assertArrayEquals(clearSegment, decrypted)
        assertEquals(0L, bounded.bytesRemaining)
        assertEquals(90, response.read())
    }

    @Test
    fun resolvesImplicitByteRangeOffsetsFromThePreviousRangeForTheSameURI() {
        val playlist = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-BYTERANGE:10@0
                #EXTINF:4.0,
                shared.ts
                #EXT-X-BYTERANGE:5
                #EXTINF:4.0,
                shared.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            baseUrl,
        )
        assertEquals(0L, playlist.segments[0].rangeStart)
        assertEquals(10L, playlist.segments[1].rangeStart)
        assertEquals(5L, playlist.segments[1].rangeLength)
    }

    @Test
    fun retainsEncryptedByteRangeAndSequenceIVForTheDownloader() {
        val playlist = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-MEDIA-SEQUENCE:9
                #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
                #EXT-X-BYTERANGE:32@64
                #EXTINF:4.0,
                shared.ts
                #EXT-X-ENDLIST
            """.trimIndent(),
            baseUrl,
        )
        val segment = playlist.segments.single()
        assertEquals(64L, segment.rangeStart)
        assertEquals(32L, segment.rangeLength)
        assertEquals("https://cdn.example.test/path/key.bin", segment.keyUrl)
        assertEquals(9.toByte(), segment.iv?.last())
    }

    @Test
    fun keepsAESKeyRotationAndImplicitSequenceIVOnEncryptedRanges() {
        val playlist = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-MEDIA-SEQUENCE:20
                #EXT-X-KEY:METHOD=AES-128,URI="key-a.bin"
                #EXT-X-BYTERANGE:16@0
                #EXTINF:4.0,
                shared.ts
                #EXT-X-KEY:METHOD=AES-128,URI="key-b.bin",IV=0x2A
                #EXT-X-BYTERANGE:32
                #EXTINF:4.0,
                shared.ts
                #EXT-X-ENDLIST
            """.trimIndent(), baseUrl,
        )
        assertEquals("https://cdn.example.test/path/key-a.bin", playlist.segments[0].keyUrl)
        assertEquals(20.toByte(), playlist.segments[0].iv?.last())
        assertEquals("https://cdn.example.test/path/key-b.bin", playlist.segments[1].keyUrl)
        assertEquals(16L, playlist.segments[1].rangeStart)
        assertEquals(32L, playlist.segments[1].rangeLength)
        assertEquals(42.toByte(), playlist.segments[1].iv?.last())
    }

    @Test
    fun rejectsEncryptedMapsWithoutIVAndKeepsDiscontinuityBoundaries() {
        val missingMapIv = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            one.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            HlsPlaylistParser.parse(missingMapIv, baseUrl)
        }.message.orEmpty().contains("explicit IV"))

        val discontinuity = """
            #EXTM3U
            #EXTINF:4.0,
            one.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:4.0,
            two.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsedDiscontinuity = HlsPlaylistParser.parse(discontinuity, baseUrl)
        assertTrue(parsedDiscontinuity.hasDiscontinuities)
        assertEquals(listOf(0L, 1L), parsedDiscontinuity.segments.map { it.discontinuitySequence })
    }

    @Test
    fun keepsChangingInitializationMapsAttachedToTheCorrectMediaSegment() {
        val parsed = HlsPlaylistParser.parse("""
            #EXTM3U
            #EXT-X-MAP:URI="init-a.mp4"
            #EXTINF:4.0,
            one.m4s
            #EXT-X-MAP:URI="init-b.mp4"
            #EXTINF:4.0,
            two.m4s
            #EXT-X-ENDLIST
        """.trimIndent(), baseUrl)
        assertTrue(parsed.hasChangingInitializationMaps)
        assertEquals(
            listOf("https://cdn.example.test/path/init-a.mp4", "https://cdn.example.test/path/init-b.mp4"),
            parsed.segments.map { it.initializationResource?.url },
        )
    }

    @Test
    fun acceptsARepeatedUnchangedInitializationMap() {
        val playlist = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-MAP:URI="init.mp4",BYTERANGE="24@0"
                #EXTINF:4.0,
                first.m4s
                #EXT-X-MAP:URI="init.mp4",BYTERANGE="24@0"
                #EXTINF:4.0,
                second.m4s
                #EXT-X-ENDLIST
            """.trimIndent(),
            baseUrl,
        )

        assertEquals(2, playlist.segments.size)
        assertEquals("https://cdn.example.test/path/init.mp4", playlist.initializationResource?.url)
        assertEquals(24L, playlist.initializationResource?.rangeLength)
    }

    @Test
    fun selectsDefaultAudioOnlyFromTheChosenVariantGroup() {
        val options = listOf(
            HlsAudioVariant("https://cdn.example.test/en.m3u8", "english", "English", isDefault = false),
            HlsAudioVariant("https://cdn.example.test/en-default.m3u8", "english", "English default", isDefault = true),
            HlsAudioVariant("https://cdn.example.test/fr.m3u8", "french", "French", isDefault = true),
        )
        assertEquals("en-default.m3u8", selectHlsAudioVariant("english", options)?.url?.substringAfterLast('/'))
        assertNull(selectHlsAudioVariant(null, options))
        assertNull(selectHlsAudioVariant("unknown", options))
    }

    @Test
    fun rejectsFragmentedMp4WhenItsInitializationMapIsMissing() {
        val playlist = """
            #EXTM3U
            #EXTINF:4.0,
            segment-1.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            HlsPlaylistParser.parse(playlist, baseUrl)
        }.message.orEmpty().contains("initialization section"))
    }

    @Test
    fun acceptsPartsCoveredByACompleteSegmentButRejectsAnUnfinishedPartTail() {
        val covered = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-PART:DURATION=1.0,URI="part-0.ts"
                #EXTINF:1.0,
                segment-0.ts
                #EXT-X-ENDLIST
            """.trimIndent(), baseUrl,
        )
        assertEquals(1, covered.segments.size)

        val partialTail = """
            #EXTM3U
            #EXTINF:1.0,
            complete.ts
            #EXT-X-PART:DURATION=0.5,URI="unfinished.ts"
            #EXT-X-ENDLIST
        """.trimIndent()
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            HlsPlaylistParser.parse(partialTail, baseUrl)
        }.message.orEmpty().contains("low-latency parts"))
    }

    @Test
    fun rejectsEncryptedInitializationRangesThatEndMidAesBlock() {
        val playlist = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x1
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="17@0"
            #EXTINF:1.0,
            segment.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        assertTrue(assertThrows(IllegalArgumentException::class.java) {
            HlsPlaylistParser.parse(playlist, baseUrl)
        }.message.orEmpty().contains("complete AES blocks"))
    }

    @Test
    fun tracksHlsMediaSequenceDurationAndProgramDateTimeAcrossSegments() {
        val playlist = HlsPlaylistParser.parse(
            """
                #EXTM3U
                #EXT-X-MEDIA-SEQUENCE:40
                #EXT-X-PROGRAM-DATE-TIME:2026-11-22T00:00:00Z
                #EXTINF:4.0,
                first.ts
                #EXTINF:2.5,
                second.ts
                #EXT-X-ENDLIST
            """.trimIndent(), baseUrl,
        )

        assertEquals(listOf(40L, 41L), playlist.segments.map { it.sequenceNumber })
        assertEquals(listOf(0L, 4_000_000L), playlist.segments.map { it.presentationTimeUs })
        assertEquals(4_000.0, playlist.segments[1].programDateTimeMs!! - playlist.segments[0].programDateTimeMs!!, 0.0)
    }
}
