package com.aroet.espium.browser

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Muxes already downloaded clear tracks and removes any invalid partial output on failure. */
internal object MediaTrackMuxer {
    private const val MAX_MUX_SAMPLE_SIZE_BYTES = 64 * 1024 * 1024L

    private data class TrackState(
        val extractor: MediaExtractor,
        val sourceIndex: Int,
        val destinationIndex: Int,
        val mime: String,
        val timestampOffsetUs: Long,
        val targetEndUs: Long?,
        val inputSequence: Int,
    )

    private data class SourceInput(
        val file: File,
        val targetStartUs: Long,
        val targetEndUs: Long?,
        val acceptedMimePrefixes: Set<String>,
        val requiredKind: String,
        val inputSequence: Int,
    )

    private data class SourcePlan(
        val input: SourceInput,
        val timestampOffsetUs: Long,
    )

    private data class ActiveSource(
        val extractor: MediaExtractor,
        val tracks: List<TrackState>,
    ) {
        fun release() = runCatching { extractor.release() }
    }

    fun muxDashTracks(video: File, audio: File?, output: File) =
        muxDashPeriods(listOf(video), audio?.let(::listOf), listOf(0L), output)

    /** Joins compatible fragmented-MP4 periods while shifting each period onto its MPD timeline. */
    fun muxDashPeriods(videoPeriods: List<File>, audioPeriods: List<File>?, periodStartsUs: List<Long>, output: File) =
        muxTrackPeriods(videoPeriods, periodStartsUs, audioPeriods, audioPeriods?.let { periodStartsUs }, output)

    /** Joins fragmented-MP4 tracks when their presentation timelines have different start offsets. */
    fun muxDashPeriods(
        videoPeriods: List<File>,
        audioPeriods: List<File>?,
        videoStartsUs: List<Long>,
        audioStartsUs: List<Long>?,
        output: File,
    ) = muxTrackPeriods(videoPeriods, videoStartsUs, audioPeriods, audioStartsUs, output)

    /** Muxes independently segmented tracks, allowing audio and video segment boundaries to differ. */
    fun muxTrackPeriods(
        videoFiles: List<File>,
        videoStartsUs: List<Long>,
        audioFiles: List<File>?,
        audioStartsUs: List<Long>?,
        output: File,
        videoEndTimesUs: List<Long>? = null,
        audioEndTimesUs: List<Long>? = null,
    ) {
        require(videoFiles.size == videoStartsUs.size) {
            "Video segment files don't match the output timeline."
        }
        require((audioFiles == null) == (audioStartsUs == null)) { "Audio segments are missing their output timeline." }
        require(audioFiles == null || audioFiles.size == audioStartsUs!!.size) {
            "Audio segment files don't match the output timeline."
        }
        require(videoEndTimesUs == null || videoEndTimesUs.size == videoFiles.size) {
            "Video segment end times don't match the output timeline."
        }
        require(audioEndTimesUs == null || audioFiles != null && audioEndTimesUs.size == audioFiles.size) {
            "Audio segment end times don't match the output timeline."
        }
        require(videoEndTimesUs == null || videoEndTimesUs.indices.all { videoEndTimesUs[it] > videoStartsUs[it] }) {
            "Video segment intervals must have positive duration."
        }
        require(audioEndTimesUs == null || audioEndTimesUs.indices.all { audioEndTimesUs[it] > audioStartsUs!![it] }) {
            "Audio segment intervals must have positive duration."
        }
        require(videoFiles.isNotEmpty() || !audioFiles.isNullOrEmpty()) {
            "At least one readable audio or video track is required."
        }
        output.parentFile?.mkdirs()
        output.delete()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var activeVideo: ActiveSource? = null
        var activeAudio: ActiveSource? = null
        var completed = false
        try {
            val outputMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = outputMuxer
            val destinationByKind = mutableMapOf<String, Int>()
            val referenceFormatByKind = mutableMapOf<String, MediaFormat>()
            val referenceRotationByKind = mutableMapOf<String, Int?>()

            val videoAccepted = if (audioFiles == null) setOf("video/", "audio/") else setOf("video/")
            val videoInputs = videoFiles.indices.map { index ->
                SourceInput(videoFiles[index], videoStartsUs[index], videoEndTimesUs?.get(index), videoAccepted, "video", index)
            }
            val audioInputs = audioFiles?.indices?.map { index ->
                SourceInput(audioFiles[index], audioStartsUs!![index], audioEndTimesUs?.get(index), setOf("audio/"), "audio", index)
            }.orEmpty()

            fun mediaKind(mime: String): String? = when {
                mime.startsWith("video/") -> "video"
                mime.startsWith("audio/") -> "audio"
                else -> null
            }

            fun inspect(inputs: List<SourceInput>): List<SourcePlan> = inputs.map { input ->
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(input.file.absolutePath)
                    val selectedKinds = mutableSetOf<String>()
                    val selectedTrackIndexes = mutableMapOf<String, Int>()
                    for (index in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(index)
                        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                        val kind = mediaKind(mime) ?: continue
                        if (input.acceptedMimePrefixes.none(mime::startsWith) || !selectedKinds.add(kind)) continue

                        val reference = referenceFormatByKind[kind]
                        if (reference == null) {
                            referenceFormatByKind[kind] = snapshotTrackFormat(format)
                            val rotation = format.takeIf { it.containsKey(MediaFormat.KEY_ROTATION) }
                                ?.getInteger(MediaFormat.KEY_ROTATION)
                            referenceRotationByKind[kind] = rotation
                            destinationByKind[kind] = outputMuxer.addTrack(format)
                        } else {
                            val difference = trackFormatDifference(reference, format)
                            require(difference == null) {
                                "Media segments change $kind codec configuration ($difference); a single MP4 output can't join them safely."
                            }
                            val rotation = format.takeIf { it.containsKey(MediaFormat.KEY_ROTATION) }
                                ?.getInteger(MediaFormat.KEY_ROTATION)
                            require(referenceRotationByKind[kind] == rotation) {
                                "Media segments change $kind orientation and can't be joined safely."
                            }
                        }
                        extractor.selectTrack(index)
                        selectedTrackIndexes[kind] = index
                    }
                    require(input.requiredKind in selectedKinds) {
                        "${input.requiredKind.replaceFirstChar(Char::uppercase)} segment ${input.file.name} has no readable ${input.requiredKind} track."
                    }
                    val firstSampleUs = extractor.sampleTime
                    require(firstSampleUs >= 0L) { "Media segment ${input.file.name} contains no muxable samples." }
                    val requiredTrackIndex = selectedTrackIndexes.getValue(input.requiredKind)
                    while (extractor.sampleTrackIndex >= 0 && extractor.sampleTrackIndex != requiredTrackIndex) {
                        extractor.advance()
                    }
                    require(extractor.sampleTrackIndex == requiredTrackIndex) {
                        "Media segment ${input.file.name} contains no samples for its ${input.requiredKind} track."
                    }
                    val offset = try { Math.subtractExact(input.targetStartUs, firstSampleUs) }
                    catch (_: ArithmeticException) { throw IllegalArgumentException("Media segment timestamp is too large.") }
                    SourcePlan(input, offset)
                } finally {
                    runCatching { extractor.release() }
                }
            }

            // Preflight one file at a time. Large playlists must not hold thousands of extractors
            // open simultaneously just to validate track compatibility.
            val videoPlans = inspect(videoInputs)
            val audioPlans = inspect(audioInputs)
            if (videoFiles.isNotEmpty()) require(referenceFormatByKind.containsKey("video")) {
                "Selected video segments couldn't be opened as video."
            }
            if (audioFiles != null) require(referenceFormatByKind.containsKey("audio")) {
                "Selected audio segments couldn't be opened as audio."
            }
            referenceRotationByKind["video"]?.let { rotation ->
                runCatching { outputMuxer.setOrientationHint(rotation) }
            }

            fun open(inputPlan: SourcePlan): ActiveSource {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(inputPlan.input.file.absolutePath)
                    val selectedKinds = mutableSetOf<String>()
                    val tracks = mutableListOf<TrackState>()
                    for (index in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(index)
                        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                        val kind = mediaKind(mime) ?: continue
                        if (inputPlan.input.acceptedMimePrefixes.none(mime::startsWith) || !selectedKinds.add(kind)) continue
                        val reference = referenceFormatByKind[kind]
                            ?: throw IllegalArgumentException("Media segment has an unexpected $kind track.")
                        val difference = trackFormatDifference(reference, format)
                        require(difference == null) {
                            "Media segments change $kind codec configuration ($difference); a single MP4 output can't join them safely."
                        }
                        extractor.selectTrack(index)
                        tracks += TrackState(
                            extractor = extractor,
                            sourceIndex = index,
                            destinationIndex = destinationByKind.getValue(kind),
                            mime = mime,
                            timestampOffsetUs = inputPlan.timestampOffsetUs,
                            targetEndUs = inputPlan.input.targetEndUs,
                            inputSequence = inputPlan.input.inputSequence,
                        )
                    }
                    require(inputPlan.input.requiredKind in selectedKinds) {
                        "${inputPlan.input.requiredKind.replaceFirstChar(Char::uppercase)} segment ${inputPlan.input.file.name} has no readable ${inputPlan.input.requiredKind} track."
                    }
                    return ActiveSource(extractor, tracks)
                } catch (error: Throwable) {
                    runCatching { extractor.release() }
                    throw error
                }
            }

            fun currentTrack(source: ActiveSource?): TrackState? {
                if (source == null || source.extractor.sampleTrackIndex < 0) return null
                return source.tracks.firstOrNull { it.sourceIndex == source.extractor.sampleTrackIndex }
                    ?: throw IllegalArgumentException("Media extractor selected a track that wasn't registered for muxing.")
            }

            class DestinationTrackState {
                var lastWrittenPtsUs: Long = -1L
                var lastRawSampleTimeUs: Long = -1L
                var segmentShiftUs: Long = 0L
                var intraFileShiftUs: Long = 0L
                var currentInputSequence: Int = -1
                var lastSampleDurationUs: Long = 33_333L
            }

            val destinationStates = mutableMapOf<Int, DestinationTrackState>()

            fun getTrackState(destinationIndex: Int): DestinationTrackState =
                destinationStates.getOrPut(destinationIndex) { DestinationTrackState() }

            fun presentationTime(extractor: MediaExtractor, track: TrackState): Long {
                val state = getTrackState(track.destinationIndex)
                val rawTimeUs = extractor.sampleTime
                if (rawTimeUs < 0L) return 0L
                val baseShift = track.timestampOffsetUs + state.segmentShiftUs + state.intraFileShiftUs
                return try { Math.addExact(rawTimeUs, baseShift) } catch (_: ArithmeticException) { rawTimeUs }
            }

            outputMuxer.start()
            muxerStarted = true
            var videoPlanIndex = 0
            var audioPlanIndex = 0
            var videoSamples = 0L
            var audioSamples = 0L
            val samplesByTrackAndInput = mutableMapOf<Pair<Int, Int>, Long>()
            var buffer = ByteBuffer.allocateDirect(1024 * 1024)
            val info = MediaCodec.BufferInfo()

            fun advanceFinishedSources() {
                if (activeVideo != null && activeVideo!!.extractor.sampleTrackIndex < 0) {
                    activeVideo!!.release()
                    activeVideo = null
                }
                if (activeAudio != null && activeAudio!!.extractor.sampleTrackIndex < 0) {
                    activeAudio!!.release()
                    activeAudio = null
                }
                if (activeVideo == null && videoPlanIndex < videoPlans.size) activeVideo = open(videoPlans[videoPlanIndex++])
                if (activeAudio == null && audioPlanIndex < audioPlans.size) activeAudio = open(audioPlans[audioPlanIndex++])
            }

            // Normalizes presentation timestamps per track to prevent native MediaMuxer failure
            // on streams with resetting segment timelines or B-frame decode order fluctuations.
            while (true) {
                advanceFinishedSources()
                val candidates = listOfNotNull(
                    currentTrack(activeVideo)?.let { activeVideo!!.extractor to it },
                    currentTrack(activeAudio)?.let { activeAudio!!.extractor to it },
                )
                if (candidates.isEmpty()) {
                    require(activeVideo == null && activeAudio == null) {
                        "A media segment couldn't advance to its next muxable sample."
                    }
                    break
                }
                val (nextExtractor, nextTrack) = candidates.minByOrNull { (extractor, track) ->
                    presentationTime(extractor, track)
                }!!

                val state = getTrackState(nextTrack.destinationIndex)
                val rawSampleTimeUs = nextExtractor.sampleTime

                if (state.currentInputSequence != nextTrack.inputSequence) {
                    state.currentInputSequence = nextTrack.inputSequence
                    if (state.lastWrittenPtsUs >= 0L) {
                        val currentBaseShift = nextTrack.timestampOffsetUs + state.segmentShiftUs + state.intraFileShiftUs
                        val unshiftedPts = try { Math.addExact(rawSampleTimeUs, currentBaseShift) } catch (_: ArithmeticException) { rawSampleTimeUs }
                        if (unshiftedPts <= state.lastWrittenPtsUs) {
                            val targetStartUs = state.lastWrittenPtsUs + state.lastSampleDurationUs
                            val extraShift = targetStartUs - unshiftedPts
                            if (extraShift > 0L) {
                                state.segmentShiftUs += extraShift
                            }
                        }
                    }
                } else if (state.lastRawSampleTimeUs >= 0L && rawSampleTimeUs < state.lastRawSampleTimeUs - 200_000L) {
                    if (state.lastWrittenPtsUs >= 0L) {
                        val currentBaseShift = nextTrack.timestampOffsetUs + state.segmentShiftUs + state.intraFileShiftUs
                        val unshiftedPts = try { Math.addExact(rawSampleTimeUs, currentBaseShift) } catch (_: ArithmeticException) { rawSampleTimeUs }
                        if (unshiftedPts <= state.lastWrittenPtsUs) {
                            val targetStartUs = state.lastWrittenPtsUs + state.lastSampleDurationUs
                            val extraShift = targetStartUs - unshiftedPts
                            if (extraShift > 0L) {
                                state.intraFileShiftUs += extraShift
                            }
                        }
                    }
                }

                val calculatedPtsUs = presentationTime(nextExtractor, nextTrack)
                val presentationTimeUs = if (state.lastWrittenPtsUs >= 0L) {
                    maxOf(calculatedPtsUs, state.lastWrittenPtsUs)
                } else {
                    maxOf(0L, calculatedPtsUs)
                }

                if (nextTrack.targetEndUs != null && presentationTimeUs >= nextTrack.targetEndUs) {
                    // EXTINF defines this segment's presentation interval. Clip samples that
                    // spill into the next interval instead of shifting every later segment.
                    nextExtractor.advance()
                    continue
                }
                val size = nextExtractor.sampleSize
                require(size in 1..MAX_MUX_SAMPLE_SIZE_BYTES) { "Media sample is empty or too large to mux safely" }
                if (buffer.capacity() < size.toInt()) buffer = ByteBuffer.allocateDirect(size.toInt())
                buffer.clear()
                val read = nextExtractor.readSampleData(buffer, 0)
                require(read > 0) { "Media sample couldn't be read" }
                val sampleFlags = nextExtractor.sampleFlags
                require(sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) {
                    "Encrypted media samples can't be muxed"
                }
                var muxerFlags = 0
                if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                    muxerFlags = muxerFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                }
                if (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME != 0) {
                    muxerFlags = muxerFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                }
                info.set(0, read, presentationTimeUs, muxerFlags)
                outputMuxer.writeSampleData(nextTrack.destinationIndex, buffer, info)

                if (presentationTimeUs > state.lastWrittenPtsUs && state.lastWrittenPtsUs >= 0L) {
                    val delta = presentationTimeUs - state.lastWrittenPtsUs
                    if (delta in 1_000L..500_000L) {
                        state.lastSampleDurationUs = delta
                    }
                }
                state.lastWrittenPtsUs = presentationTimeUs
                state.lastRawSampleTimeUs = rawSampleTimeUs

                val sourceSampleKey = nextTrack.destinationIndex to nextTrack.inputSequence
                samplesByTrackAndInput[sourceSampleKey] = (samplesByTrackAndInput[sourceSampleKey] ?: 0L) + 1L
                if (nextTrack.mime.startsWith("video/")) videoSamples++ else if (nextTrack.mime.startsWith("audio/")) audioSamples++
                nextExtractor.advance()
            }
            if (videoFiles.isNotEmpty()) require(videoSamples > 0L) { "Selected video representation contains no muxable samples" }
            if (audioFiles != null) require(audioSamples > 0L) { "Selected audio representation contains no muxable samples" }
            val videoDestination = destinationByKind["video"]
            videoPlans.forEach { plan ->
                require(videoDestination != null && samplesByTrackAndInput[videoDestination to plan.input.inputSequence] != null) {
                    "Video segment ${plan.input.file.name} has no samples inside its playlist interval."
                }
            }
            val audioDestination = destinationByKind["audio"]
            audioPlans.forEach { plan ->
                require(audioDestination != null && samplesByTrackAndInput[audioDestination to plan.input.inputSequence] != null) {
                    "Audio segment ${plan.input.file.name} has no samples inside its playlist interval."
                }
            }
            outputMuxer.stop()
            muxerStarted = false
            validateOutput(output, expectVideo = videoFiles.isNotEmpty(), expectAudio = audioFiles != null)
            completed = true
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            activeVideo?.release()
            activeAudio?.release()
            if (!completed) output.delete()
        }
    }

    private fun trackFormatDifference(reference: MediaFormat, candidate: MediaFormat): String? {
        val keys = listOf(
            MediaFormat.KEY_MIME,
            MediaFormat.KEY_WIDTH,
            MediaFormat.KEY_HEIGHT,
            MediaFormat.KEY_SAMPLE_RATE,
            MediaFormat.KEY_CHANNEL_COUNT,
            MediaFormat.KEY_PROFILE,
            MediaFormat.KEY_LEVEL,
            MediaFormat.KEY_ROTATION,
            MediaFormat.KEY_FRAME_RATE,
            "color-standard",
            "color-transfer",
            "color-range",
            "pixel-aspect-ratio-width",
            "pixel-aspect-ratio-height",
        )
        keys.forEach { key ->
            val hasReference = reference.containsKey(key)
            val hasCandidate = candidate.containsKey(key)
            if (hasReference != hasCandidate) return "$key is present in only one period"
            if (hasReference) {
                val referenceValue = formatValue(reference, key)
                val candidateValue = formatValue(candidate, key)
                if (referenceValue != candidateValue) return "$key changed ($referenceValue → $candidateValue)"
            }
        }
        for (key in (0..3).map { "csd-$it" } + listOf("hdr-static-info", "hdr10-plus-info")) {
            val hasReference = reference.containsKey(key)
            val hasCandidate = candidate.containsKey(key)
            if (hasReference != hasCandidate) return "$key is present in only one period"
            if (hasReference) {
                val left = formatBufferBytes(reference, key) ?: return "$key can't be read from the first period"
                val right = formatBufferBytes(candidate, key) ?: return "$key can't be read from the next period"
                if (!left.contentEquals(right)) return "$key changed (${left.size} vs ${right.size} bytes)"
            }
        }
        return null
    }

    private fun formatValue(format: MediaFormat, key: String): String =
        runCatching { format.getString(key) }.getOrNull() ?:
            runCatching { format.getInteger(key).toString() }.getOrDefault("unreadable")

    private fun formatBufferBytes(format: MediaFormat, key: String): ByteArray? =
        runCatching {
            val data = format.getByteBuffer(key)?.duplicate() ?: error("Missing $key")
            data.position(0)
            ByteArray(data.remaining()).also(data::get)
        }.getOrNull()

    /** Stores an immutable comparison snapshot before MediaMuxer can touch the extractor format. */
    private fun snapshotTrackFormat(source: MediaFormat): MediaFormat {
        val snapshot = MediaFormat()
        val integerKeys = listOf(
            MediaFormat.KEY_WIDTH,
            MediaFormat.KEY_HEIGHT,
            MediaFormat.KEY_SAMPLE_RATE,
            MediaFormat.KEY_CHANNEL_COUNT,
            MediaFormat.KEY_PROFILE,
            MediaFormat.KEY_LEVEL,
            MediaFormat.KEY_ROTATION,
            MediaFormat.KEY_FRAME_RATE,
            "color-standard",
            "color-transfer",
            "color-range",
            "pixel-aspect-ratio-width",
            "pixel-aspect-ratio-height",
        )
        source.getString(MediaFormat.KEY_MIME)?.let { snapshot.setString(MediaFormat.KEY_MIME, it) }
        integerKeys.filter(source::containsKey).forEach { key ->
            snapshot.setInteger(key, source.getInteger(key))
        }
        for (key in (0..3).map { "csd-$it" } + listOf("hdr-static-info", "hdr10-plus-info")) {
            if (source.containsKey(key)) {
                val data = source.getByteBuffer(key)?.duplicate() ?: continue
                data.position(0)
                snapshot.setByteBuffer(key, ByteBuffer.wrap(ByteArray(data.remaining()).also(data::get)))
            }
        }
        return snapshot
    }

    private fun validateOutput(output: File, expectVideo: Boolean, expectAudio: Boolean) {
        require(output.isFile && output.length() > 0L) { "Muxer produced an empty output file" }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(output.absolutePath)
            var hasVideo = false
            var hasAudio = false
            val sampleCounts = LongArray(extractor.trackCount)
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
                hasVideo = hasVideo || mime.startsWith("video/")
                hasAudio = hasAudio || mime.startsWith("audio/")
                extractor.selectTrack(index)
            }
            require(hasVideo || hasAudio) { "Muxer output has no readable audio or video track" }
            require(!expectVideo || hasVideo) { "Muxer output has no video track" }
            require(!expectAudio || hasAudio) { "Muxer output is missing the selected audio track" }
            while (true) {
                val trackIndex = extractor.sampleTrackIndex
                if (trackIndex < 0) break
                // MediaExtractor traverses samples in decode order; B-frame presentation timestamps
                // can move backwards without making the muxed MP4 invalid.
                val timestamp = extractor.sampleTime
                require(timestamp >= 0L) { "Muxer output contains a sample with an invalid timestamp" }
                val sampleSize = extractor.sampleSize
                require(sampleSize > 0L) { "Muxer output contains an empty sample" }
                sampleCounts[trackIndex]++
                extractor.advance()
            }
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if ((expectVideo && mime.startsWith("video/")) || (expectAudio && mime.startsWith("audio/"))) {
                    require(sampleCounts[index] > 0L) { "Muxer output contains an empty media track" }
                    val duration = format.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }
                        ?.getLong(MediaFormat.KEY_DURATION)
                    require(duration == null || duration > 0L) { "Muxer output has an invalid track duration" }
                }
            }
        } finally {
            runCatching { extractor.release() }
        }
    }
}
