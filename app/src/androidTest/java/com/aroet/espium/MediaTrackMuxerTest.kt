package com.aroet.espium.browser

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.nio.ByteOrder
import java.io.File
import org.junit.Assume
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaTrackMuxerTest {
    @Test
    fun invalidVideoInputFailsAndRemovesAnyStaleMuxOutput() {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "muxer-test")
            .apply { mkdirs() }
        val invalidVideo = File(directory, "invalid-video.bin").apply { writeText("not a media container") }
        val output = File(directory, "output.mp4").apply { writeText("stale output") }

        try {
            assertThrows(Exception::class.java) {
                MediaTrackMuxer.muxDashTracks(invalidVideo, null, output)
            }
            assertFalse(output.exists())
        } finally {
            invalidVideo.delete()
            output.delete()
            directory.delete()
        }
    }

    @Test
    fun clipsSegmentSamplesToPlaylistIntervalsWithoutCumulativeTimestampShifts() {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "muxer-segment-interval-test")
            .apply { mkdirs() }
        val segment = File(directory, "segment.mp4")
        val output = File(directory, "joined.mp4")
        try {
            val hasCompatibleAvcEncoder = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) } &&
                    runCatching {
                        info.getCapabilitiesForType("video/avc").colorFormats.any {
                            it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
                                it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                        }
                    }.getOrDefault(false)
            }
            Assume.assumeTrue("Device doesn't expose an AVC encoder for the timeline fixture", hasCompatibleAvcEncoder)
            encodeVideoFixture(segment)

            MediaTrackMuxer.muxTrackPeriods(
                videoFiles = listOf(segment, segment),
                videoStartsUs = listOf(0L, 400_000L),
                audioFiles = null,
                audioStartsUs = null,
                output = output,
                videoEndTimesUs = listOf(400_000L, 800_000L),
            )

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(output.absolutePath)
                val videoTrack = (0 until extractor.trackCount).first { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
                }
                extractor.selectTrack(videoTrack)
                var lastPtsUs = -1L
                var sampleCount = 0L
                while (extractor.sampleTrackIndex >= 0) {
                    val ptsUs = extractor.sampleTime
                    assertTrue("Muxed sample timestamps must not move backwards", ptsUs >= lastPtsUs)
                    lastPtsUs = ptsUs
                    sampleCount++
                    extractor.advance()
                }
                assertEquals("Both 400 ms intervals should retain four 10 fps samples", 8L, sampleCount)
                assertEquals("The next segment should keep its original 400 ms start", 700_000L, lastPtsUs)
            } finally {
                extractor.release()
            }
        } finally {
            segment.delete()
            output.delete()
            directory.delete()
        }
    }

    @Test
    fun muxesRealEncodedVideoAndAudioAndReopensSynchronizedOutput() {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "muxer-success-test")
            .apply { mkdirs() }
        val videoOnly = File(directory, "video-only.mp4")
        val audioOnly = File(directory, "audio-only.mp4")
        val output = File(directory, "combined.mp4")
        try {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            val hasAvcEncoder = codecs.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) } &&
                    runCatching {
                        info.getCapabilitiesForType("video/avc").colorFormats.any {
                            it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
                                it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                        }
                    }.getOrDefault(false)
            }
            val hasAacEncoder = codecs.any { info ->
                info.isEncoder && info.supportedTypes.any { it.equals("audio/mp4a-latm", true) }
            }
            Assume.assumeTrue("Device doesn't expose compatible AVC and AAC encoders", hasAvcEncoder && hasAacEncoder)
            encodeVideoFixture(videoOnly)
            encodeAudioFixture(audioOnly)

            MediaTrackMuxer.muxDashTracks(videoOnly, audioOnly, output)

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(output.absolutePath)
                var videoTrack = -1
                var audioTrack = -1
                var videoDurationUs = 0L
                var audioDurationUs = 0L
                for (track in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(track)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime == "video/avc") {
                        videoTrack = track
                        videoDurationUs = format.getLong(MediaFormat.KEY_DURATION)
                    }
                    if (mime == "audio/mp4a-latm") {
                        audioTrack = track
                        audioDurationUs = format.getLong(MediaFormat.KEY_DURATION)
                    }
                }
                assertTrue("AVC track is missing", videoTrack >= 0)
                assertTrue("AAC track is missing", audioTrack >= 0)
                assertTrue("Video duration isn't present", videoDurationUs > 0L)
                assertTrue("Audio duration isn't present", audioDurationUs > 0L)

                val counts = LongArray(extractor.trackCount)
                val lastPts = mutableMapOf<Int, Long>()
                extractor.selectTrack(videoTrack)
                extractor.selectTrack(audioTrack)
                while (extractor.sampleTrackIndex >= 0) {
                    val track = extractor.sampleTrackIndex
                    val pts = extractor.sampleTime
                    assertTrue("Negative sample presentation timestamp", pts >= 0L)
                    assertTrue("Timestamp went backwards on track $track", pts >= (lastPts[track] ?: -1L))
                    lastPts[track] = pts
                    counts[track]++
                    extractor.advance()
                }
                assertTrue("Video has no encoded samples", counts[videoTrack] > 0L)
                assertTrue("Audio has no encoded samples", counts[audioTrack] > 0L)
                assertTrue("AV sample timelines are unexpectedly far apart", kotlin.math.abs(videoDurationUs - audioDurationUs) < 300_000L)
            } finally {
                extractor.release()
            }
        } finally {
            videoOnly.delete()
            audioOnly.delete()
            output.delete()
            directory.delete()
        }
    }

    @Test
    fun muxesCompatiblePeriodsOnTheMPDTimeline() {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "muxer-period-test")
            .apply { mkdirs() }
        val videoOne = File(directory, "video-1.mp4")
        val audioOne = File(directory, "audio-1.mp4")
        val output = File(directory, "joined.mp4")
        try {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            Assume.assumeTrue("Device doesn't expose AVC/AAC encoders", codecs.any { it.isEncoder && it.supportedTypes.any { type -> type.equals("video/avc", true) } } &&
                codecs.any { it.isEncoder && it.supportedTypes.any { type -> type.equals("audio/mp4a-latm", true) } })
            encodeVideoFixture(videoOne)
            encodeAudioFixture(audioOne)

            MediaTrackMuxer.muxDashPeriods(
                videoPeriods = listOf(videoOne, videoOne),
                audioPeriods = listOf(audioOne, audioOne),
                periodStartsUs = listOf(0L, 2_000_000L),
                output = output,
            )

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(output.absolutePath)
                val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                val video = tracks.first { it.getString(MediaFormat.KEY_MIME) == "video/avc" }
                val audio = tracks.first { it.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" }
                assertTrue(video.getLong(MediaFormat.KEY_DURATION) > 2_500_000L)
                assertTrue(audio.getLong(MediaFormat.KEY_DURATION) > 2_500_000L)
            } finally {
                extractor.release()
            }
        } finally {
            listOf(videoOne, audioOne, output).forEach(File::delete)
            directory.delete()
        }
    }

    @Test
    fun muxesSeparateTracksEvenWhenAudioAndVideoHaveDifferentSegmentCounts() {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "muxer-independent-track-test")
            .apply { mkdirs() }
        val video = File(directory, "video.mp4")
        val audio = File(directory, "audio.mp4")
        val output = File(directory, "joined-independent-tracks.mp4")
        try {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            Assume.assumeTrue("Device doesn't expose AVC/AAC encoders",
                codecs.any { it.isEncoder && it.supportedTypes.any { type -> type.equals("video/avc", true) } } &&
                    codecs.any { it.isEncoder && it.supportedTypes.any { type -> type.equals("audio/mp4a-latm", true) } })
            encodeVideoFixture(video)
            encodeAudioFixture(audio)

            MediaTrackMuxer.muxTrackPeriods(
                videoFiles = listOf(video),
                videoStartsUs = listOf(0L),
                audioFiles = listOf(audio, audio),
                audioStartsUs = listOf(0L, 600_000L),
                output = output,
            )

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(output.absolutePath)
                val mimes = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                assertTrue("AVC track is missing", mimes.contains("video/avc"))
                assertTrue("AAC track is missing", mimes.contains("audio/mp4a-latm"))
            } finally {
                extractor.release()
            }
        } finally {
            listOf(video, audio, output).forEach(File::delete)
            directory.delete()
        }
    }

    @Test
    fun muxesSegmentsWithResettingTimestampsWithoutDecreasingTimestampError() {
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "muxer-reset-test")
            .apply { mkdirs() }
        val videoSegment = File(directory, "video-seg.mp4")
        val output = File(directory, "joined-reset-timestamps.mp4")
        try {
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            Assume.assumeTrue(
                "Device doesn't expose AVC encoder",
                codecs.any { info ->
                    info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) }
                },
            )
            encodeVideoFixture(videoSegment)

            // Mux video segments whose internal timestamps reset or restart at 0L
            MediaTrackMuxer.muxTrackPeriods(
                videoFiles = listOf(videoSegment, videoSegment),
                videoStartsUs = listOf(0L, 0L),
                audioFiles = null,
                audioStartsUs = null,
                output = output,
            )

            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(output.absolutePath)
                val videoTrack = (0 until extractor.trackCount).first { index ->
                    extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
                }
                extractor.selectTrack(videoTrack)
                var lastPtsUs = -1L
                var sampleCount = 0L
                while (extractor.sampleTrackIndex >= 0) {
                    val ptsUs = extractor.sampleTime
                    assertTrue("Sample presentation timestamps must be monotonically non-decreasing", ptsUs >= lastPtsUs)
                    lastPtsUs = ptsUs
                    sampleCount++
                    extractor.advance()
                }
                assertTrue("Output should contain samples from both segments", sampleCount >= 10L)
            } finally {
                extractor.release()
            }
        } finally {
            videoSegment.delete()
            output.delete()
            directory.delete()
        }
    }

    private fun encodeVideoFixture(output: File) {
        val width = 128
        val height = 96
        val codecInfo = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) } &&
                runCatching {
                    info.getCapabilitiesForType("video/avc").colorFormats.any {
                        it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
                            it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                    }
                }.getOrDefault(false)
        } ?: throw IllegalStateException("No AVC encoder with planar YUV420 input is available")
        val colorFormat = codecInfo.getCapabilitiesForType("video/avc").colorFormats.first {
            it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
                it == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        }
        val format = MediaFormat.createVideoFormat("video/avc", width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        encodeFixture(codecInfo.name, format, output) { input, frameIndex ->
            val ySize = width * height
            val chromaSize = ySize / 4
            val required = ySize + 2 * chromaSize
            require(input.capacity() >= required) { "AVC input buffer is too small" }
            input.clear()
            repeat(ySize) { input.put(16.toByte()) }
            if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
                repeat(chromaSize) { input.put((96 + frameIndex % 32).toByte()) }
                repeat(chromaSize) { input.put((160 - frameIndex % 32).toByte()) }
            } else {
                repeat(chromaSize) {
                    input.put((96 + frameIndex % 32).toByte())
                    input.put((160 - frameIndex % 32).toByte())
                }
            }
            required
        }
    }

    private fun encodeAudioFixture(output: File) {
        val mime = "audio/mp4a-latm"
        val codecInfo = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, true) }
        } ?: throw IllegalStateException("No AAC encoder is available")
        val sampleRate = 44_100
        val channels = 2
        val samplesPerBuffer = 1_024
        val format = MediaFormat.createAudioFormat(mime, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, samplesPerBuffer * channels * 2)
        }
        encodeFixture(codecInfo.name, format, output) { input, frameIndex ->
            val byteCount = samplesPerBuffer * channels * 2
            require(input.capacity() >= byteCount) { "AAC input buffer is too small" }
            input.clear()
            input.order(ByteOrder.LITTLE_ENDIAN)
            val baseSample = frameIndex * samplesPerBuffer
            repeat(samplesPerBuffer) { sample ->
                val phase = 2.0 * Math.PI * 440.0 * (baseSample + sample) / sampleRate
                val value = (kotlin.math.sin(phase) * 4_000.0).toInt().toShort()
                input.putShort(value)
                input.putShort(value)
            }
            byteCount
        }
    }

    private fun encodeFixture(
        codecName: String,
        format: MediaFormat,
        output: File,
        fillInput: (java.nio.ByteBuffer, Int) -> Int,
    ) {
        val video = format.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
        val frameCount = if (video) 6 else 24
        val frameDurationUs = if (video) 100_000L else 1_024L * 1_000_000L / 44_100L
        val codec = MediaCodec.createByCodecName(codecName)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var completed = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var outputTrack = -1
            var inputIndex = 0
            var inputEos = false
            var outputEos = false
            var idleRounds = 0
            val info = MediaCodec.BufferInfo()
            while (!outputEos) {
                if (!inputEos) {
                    val inputBufferIndex = codec.dequeueInputBuffer(10_000L)
                    if (inputBufferIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputBufferIndex)
                            ?: throw IllegalStateException("Encoder returned no input buffer")
                        if (inputIndex < frameCount) {
                            val size = fillInput(inputBuffer, inputIndex)
                            codec.queueInputBuffer(inputBufferIndex, 0, size, inputIndex * frameDurationUs, 0)
                            inputIndex++
                        } else {
                            codec.queueInputBuffer(inputBufferIndex, 0, 0, inputIndex * frameDurationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000L)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        idleRounds++
                        check(idleRounds < 500) { "Encoder timed out before producing a complete fixture" }
                    }
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "Encoder changed output format more than once" }
                        outputTrack = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    else -> if (outputIndex >= 0) {
                        val encoded = codec.getOutputBuffer(outputIndex)
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            check(muxerStarted && outputTrack >= 0 && encoded != null) { "Encoder produced data before its output format" }
                            val sample = encoded!!.duplicate().apply {
                                position(info.offset)
                                limit(info.offset + info.size)
                            }
                            val sampleInfo = MediaCodec.BufferInfo().apply {
                                set(0, info.size, info.presentationTimeUs, info.flags)
                            }
                            muxer.writeSampleData(outputTrack, sample, sampleInfo)
                        }
                        outputEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            check(muxerStarted) { "Encoder produced no output format" }
            muxer.stop()
            muxerStarted = false
            completed = output.isFile && output.length() > 0L
            check(completed) { "Encoder produced an empty media fixture" }
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { codec.stop() }
            codec.release()
            if (!completed) output.delete()
        }
    }
}
