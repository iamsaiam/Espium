package com.aroet.espium.browser

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes a selected audio track and writes an AAC/M4A audio-only file at a requested preset. */
internal object MediaAudioTranscoder {
    private const val AAC_MIME = "audio/mp4a-latm"
    private const val AAC_LC_PROFILE = MediaCodecInfo.CodecProfileLevel.AACObjectLC
    private const val CODEC_TIMEOUT_US = 10_000L
    private val bitratePresetsKbps = listOf(128, 192, 256, 320)
    private val codecMutex = Mutex()
    private data class EncoderPreset(val bitrateKbps: Int, val sampleRate: Int, val codecName: String)

    private val supportedEncoderPresets by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val codecInfos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrDefault(emptyArray())
        bitratePresetsKbps.mapNotNull { bitrateKbps ->
            codecInfos.asSequence()
                .filter { it.isEncoder && it.supportedTypes.any { type -> type.equals(AAC_MIME, true) } }
                .mapNotNull { info ->
                    runCatching {
                        val capabilities = info.getCapabilitiesForType(AAC_MIME)
                        val audio = capabilities.audioCapabilities ?: return@runCatching null
                        val sampleRate = listOf(48_000, 44_100).firstOrNull { rate ->
                            audio.isSampleRateSupported(rate) &&
                                audio.bitrateRange.contains(bitrateKbps * 1_000) &&
                                capabilities.isFormatSupported(
                                    MediaFormat.createAudioFormat(AAC_MIME, rate, 2).apply {
                                        setInteger(MediaFormat.KEY_AAC_PROFILE, AAC_LC_PROFILE)
                                        setInteger(MediaFormat.KEY_BIT_RATE, bitrateKbps * 1_000)
                                        setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                                    },
                                )
                        } ?: return@runCatching null
                        EncoderPreset(bitrateKbps, sampleRate, info.name)
                    }.getOrNull()
                }
                .firstOrNull()
        }
    }

    private fun encoderSupportsSampleRate(preset: EncoderPreset, sampleRate: Int): Boolean {
        return runCatching {
            val codec = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .firstOrNull { it.name == preset.codecName }
                ?: return@runCatching false
            val capabilities = codec.getCapabilitiesForType(AAC_MIME)
            val audio = capabilities.audioCapabilities ?: return@runCatching false
            audio.isSampleRateSupported(sampleRate) &&
                audio.bitrateRange.contains(preset.bitrateKbps * 1_000) &&
                capabilities.isFormatSupported(
                    MediaFormat.createAudioFormat(AAC_MIME, sampleRate, 2).apply {
                        setInteger(MediaFormat.KEY_AAC_PROFILE, AAC_LC_PROFILE)
                        setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1_000)
                        setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    },
                )
        }.getOrDefault(false)
    }

    fun supportedBitratePresetsKbps(): List<Int> = supportedEncoderPresets.map { it.bitrateKbps }

    fun estimatedOutputSizeBytes(inputFile: File, bitrateKbps: Int): Long? {
        return runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(inputFile.absolutePath)
                val format = (0 until extractor.trackCount)
                    .map(extractor::getTrackFormat)
                    .firstOrNull { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/", true) }
                    ?: return@runCatching null
                val durationUs = format.takeIf { it.containsKey(MediaFormat.KEY_DURATION) }
                    ?.getLong(MediaFormat.KEY_DURATION)?.takeIf { it > 0L } ?: return@runCatching null
                Math.addExact(
                    Math.multiplyExact(durationUs, bitrateKbps.toLong() * 1_000L) / 8_000_000L,
                    1L * 1024L * 1024L,
                )
            } finally {
                extractor.release()
            }
        }.getOrNull()
    }

    suspend fun transcode(
        inputFile: File,
        outputFile: File,
        bitrateKbps: Int,
        onProgress: suspend (Int) -> Unit,
    ) = withContext(Dispatchers.IO) {
        require(bitrateKbps in bitratePresetsKbps) { "The selected audio quality isn't supported." }
        val preset = supportedEncoderPresets.firstOrNull { it.bitrateKbps == bitrateKbps }
            ?: throw IllegalArgumentException("This device's AAC encoder doesn't support ${bitrateKbps} kbps audio output.")
        require(inputFile.isFile && inputFile.length() > 0L) { "The downloaded video file is unavailable for audio conversion." }

        outputFile.parentFile?.mkdirs()
        outputFile.delete()
        val outputDirectory = outputFile.parentFile ?: outputFile.absoluteFile.parentFile
        val estimatedBytes = estimatedOutputSizeBytes(inputFile, bitrateKbps)
        if (outputDirectory != null && estimatedBytes != null) {
            val stats = android.os.StatFs(outputDirectory.absolutePath)
            val availableBytes = stats.availableBlocksLong * stats.blockSizeLong
            val requiredBytes = runCatching { Math.multiplyExact(estimatedBytes, 11L) / 10L }
                .getOrDefault(Long.MAX_VALUE)
                .coerceAtLeast(10L * 1024L * 1024L)
            if (availableBytes > 0L && availableBytes < requiredBytes) {
                throw java.io.IOException("Insufficient storage space to create the M4A audio file.")
            }
        }
        codecMutex.lock()
        try {
            val context = currentCoroutineContext()
            var extractor: MediaExtractor? = null
            var decoder: MediaCodec? = null
            var encoder: MediaCodec? = null
            var muxer: MediaMuxer? = null
            var muxerStarted = false
            var outputAudioTrack = -1
            var decoderInputEnded = false
            var decoderOutputEnded = false
            var encoderInputEnded = false
            var encoderOutputEnded = false
            var inputSampleRate = 0
            var inputChannelCount = 0
            var outputSampleRate = preset.sampleRate
            val outputChannelCount = 2
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var mediaDurationUs = 0L
            var lastQueuedPresentationTimeUs = 0L
            var lastReportedProgress = -1
            val decoderInfo = MediaCodec.BufferInfo()
            val encoderInfo = MediaCodec.BufferInfo()
    
            try {
                val source = MediaExtractor().also { extractor = it }
                source.setDataSource(inputFile.absolutePath)
                val audioTrack = (0 until source.trackCount).firstOrNull { index ->
                    source.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/", true)
                } ?: throw IllegalArgumentException("No audio track was found in the downloaded video.")
                source.selectTrack(audioTrack)
                val sourceFormat = source.getTrackFormat(audioTrack)
                val sourceMime = sourceFormat.getString(MediaFormat.KEY_MIME).orEmpty()
                require(!sourceMime.contains("encrypted", true)) { "Encrypted audio tracks can't be converted." }
                mediaDurationUs = if (sourceFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    sourceFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
                } else 0L
    
                decoder = MediaCodec.createDecoderByType(sourceMime).also { codec ->
                    codec.configure(sourceFormat, null, null, 0)
                    codec.start()
                }
    
                suspend fun drainEncoder(timeoutUs: Long): Boolean {
                    val activeEncoder = encoder ?: return false
                    while (true) {
                        context.ensureActive()
                        val outputIndex = activeEncoder.dequeueOutputBuffer(encoderInfo, timeoutUs)
                        when {
                            outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                            outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                check(!muxerStarted) { "Audio encoder changed format more than once." }
                                val outputFormat = activeEncoder.outputFormat
                                val outputMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                                muxer = outputMuxer
                                outputAudioTrack = outputMuxer.addTrack(outputFormat)
                                outputMuxer.start()
                                muxerStarted = true
                            }
                            outputIndex >= 0 -> {
                                val isEndOfStream = encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                val isCodecConfig = encoderInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                                if (encoderInfo.size > 0 && !isCodecConfig) {
                                    check(muxerStarted && outputAudioTrack >= 0) { "Audio encoder didn't provide a valid output format." }
                                    val encoded = activeEncoder.getOutputBuffer(outputIndex)
                                        ?: throw java.io.IOException("Audio encoder returned an empty output buffer.")
                                    encoded.position(encoderInfo.offset)
                                    encoded.limit(encoderInfo.offset + encoderInfo.size)
                                    muxer?.writeSampleData(outputAudioTrack, encoded, encoderInfo)
                                }
                                activeEncoder.releaseOutputBuffer(outputIndex, false)
                                if (isEndOfStream) return true
                            }
                        }
                    }
                }
    
                suspend fun queueEncoderEndOfStream() {
                    val activeEncoder = encoder ?: throw IllegalStateException("Audio encoder wasn't initialized.")
                    while (!encoderInputEnded) {
                        context.ensureActive()
                        val inputIndex = activeEncoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            activeEncoder.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                lastQueuedPresentationTimeUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            encoderInputEnded = true
                        } else drainEncoder(0L)
                    }
                }
    
                suspend fun queuePcm(pcm: ByteArray, presentationTimeUs: Long) {
                    val activeEncoder = encoder ?: throw IllegalStateException("Audio encoder wasn't initialized.")
                    val bytesPerFrame = outputChannelCount * 2
                    var offset = 0
                    var queuedFrames = 0L
                    while (offset < pcm.size) {
                        context.ensureActive()
                        val inputIndex = activeEncoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex < 0) {
                            drainEncoder(0L)
                            continue
                        }
                        val input = activeEncoder.getInputBuffer(inputIndex)
                            ?: throw java.io.IOException("Audio encoder input buffer is unavailable.")
                        input.clear()
                        val available = input.remaining().coerceAtMost(pcm.size - offset)
                        val chunkSize = available - (available % bytesPerFrame)
                        if (chunkSize <= 0) {
                            throw java.io.IOException("Audio encoder input buffer is too small for one PCM frame.")
                        }
                        input.put(pcm, offset, chunkSize)
                        val frameCount = chunkSize / bytesPerFrame
                        val pts = presentationTimeUs + queuedFrames * 1_000_000L / outputSampleRate
                        activeEncoder.queueInputBuffer(inputIndex, 0, chunkSize, pts, 0)
                        lastQueuedPresentationTimeUs = pts
                        queuedFrames += frameCount
                        offset += chunkSize
                        drainEncoder(0L)
                    }
                }
    
                while (!encoderOutputEnded) {
                    context.ensureActive()
                    var madeProgress = false
                    val activeDecoder = decoder
    
                    if (!decoderInputEnded) {
                        val inputIndex = activeDecoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val input = activeDecoder.getInputBuffer(inputIndex)
                                ?: throw java.io.IOException("Audio decoder input buffer is unavailable.")
                            input.clear()
                            val sampleSize = source.readSampleData(input, 0)
                            if (sampleSize < 0) {
                                activeDecoder.queueInputBuffer(inputIndex, 0, 0, lastQueuedPresentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                decoderInputEnded = true
                            } else {
                                require(source.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) {
                                    "Encrypted media samples can't be converted."
                                }
                                val sampleTimeUs = source.sampleTime.coerceAtLeast(0L)
                                activeDecoder.queueInputBuffer(inputIndex, 0, sampleSize, sampleTimeUs, 0)
                                source.advance()
                            }
                            madeProgress = true
                        }
                    }
    
                    val decodedIndex = activeDecoder.dequeueOutputBuffer(decoderInfo, CODEC_TIMEOUT_US)
                    when {
                        decodedIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val pcmFormat = activeDecoder.outputFormat
                            inputSampleRate = pcmFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            inputChannelCount = pcmFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            pcmEncoding = if (pcmFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else AudioFormat.ENCODING_PCM_16BIT
                            require(inputSampleRate in 8_000..192_000 && inputChannelCount in 1..8) {
                                "The detected audio layout isn't supported for conversion."
                            }
                            outputSampleRate = inputSampleRate.takeIf { encoderSupportsSampleRate(preset, it) }
                                ?: preset.sampleRate
                            val encoderFormat = MediaFormat.createAudioFormat(AAC_MIME, outputSampleRate, outputChannelCount).apply {
                                setInteger(MediaFormat.KEY_AAC_PROFILE, AAC_LC_PROFILE)
                                setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateKbps * 1_000)
                                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 256 * 1024)
                            }
                            encoder = MediaCodec.createByCodecName(preset.codecName).also { codec ->
                                codec.configure(encoderFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                                codec.start()
                            }
                            madeProgress = true
                        }
                        decodedIndex >= 0 -> {
                            val isEndOfStream = decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            if (decoderInfo.size > 0) {
                                val decoded = activeDecoder.getOutputBuffer(decodedIndex)
                                    ?: throw java.io.IOException("Audio decoder returned an empty output buffer.")
                                decoded.position(decoderInfo.offset)
                                decoded.limit(decoderInfo.offset + decoderInfo.size)
                                val rawPcm = ByteArray(decoderInfo.size)
                                decoded.get(rawPcm)
                                val stereoPcm = normalizePcm(rawPcm, pcmEncoding, inputChannelCount)
                                val resampledPcm = resamplePcm16(stereoPcm, outputChannelCount, inputSampleRate, outputSampleRate)
                                queuePcm(resampledPcm, decoderInfo.presentationTimeUs.coerceAtLeast(0L))
                                if (mediaDurationUs > 0L) {
                                    val progress = ((decoderInfo.presentationTimeUs.coerceAtLeast(0L) * 100L) / mediaDurationUs)
                                        .toInt().coerceIn(0, 99)
                                    if (progress > lastReportedProgress) {
                                        lastReportedProgress = progress
                                        onProgress(progress)
                                    }
                                }
                            }
                            activeDecoder.releaseOutputBuffer(decodedIndex, false)
                            if (isEndOfStream) decoderOutputEnded = true
                            madeProgress = true
                        }
                    }
    
                    if (decoderOutputEnded && !encoderInputEnded) {
                        queueEncoderEndOfStream()
                        madeProgress = true
                    }
                    if (encoder != null) {
                        val ended = drainEncoder(if (madeProgress) 0L else CODEC_TIMEOUT_US)
                        if (ended) encoderOutputEnded = true
                    }
                }
    
                check(muxerStarted) { "Audio encoder didn't produce an M4A output track." }
                muxer?.stop()
                muxerStarted = false
                check(outputFile.isFile && outputFile.length() > 0L) {
                    "Audio conversion produced no playable output."
                }
                validateAudioOnlyOutput(outputFile)
                onProgress(100)
            } catch (error: Exception) {
                outputFile.delete()
                throw error
            } finally {
                runCatching { decoder?.stop() }
                runCatching { decoder?.release() }
                runCatching { encoder?.stop() }
                runCatching { encoder?.release() }
                if (muxerStarted) runCatching { muxer?.stop() }
                runCatching { muxer?.release() }
                runCatching { extractor?.release() }
            }
        } finally {
            codecMutex.unlock()
        }
    }

    private fun normalizePcm(data: ByteArray, encoding: Int, inputChannels: Int): ByteArray {
        require(inputChannels in 1..8) { "Unsupported audio channel layout." }
        val samples = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                require(data.size % (inputChannels * 2) == 0) { "Audio decoder returned an incomplete PCM frame." }
                val source = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                ShortArray(source.remaining()).also { source.get(it) }
            }
            AudioFormat.ENCODING_PCM_FLOAT -> {
                require(data.size % (inputChannels * 4) == 0) { "Audio decoder returned an incomplete PCM frame." }
                val source = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                val floatSamples = FloatArray(source.remaining()).also { source.get(it) }
                ShortArray(floatSamples.size) { index ->
                    (floatSamples[index].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()
                }
            }
            else -> throw IllegalArgumentException("This audio decoder returned an unsupported PCM encoding.")
        }
        val inputFrames = samples.size / inputChannels
        val output = ByteBuffer.allocate(inputFrames * 2 * 2).order(ByteOrder.LITTLE_ENDIAN)
        if (inputChannels == 1) {
            samples.forEach { sample -> output.putShort(sample).putShort(sample) }
        } else if (inputChannels == 2) {
            samples.forEach(output::putShort)
        } else {
            for (frame in 0 until inputFrames) {
                val base = frame * inputChannels
                val left = samples[base].toDouble()
                val right = samples[base + 1].toDouble()
                var leftSum = left
                var rightSum = right
                var leftWeight = 1.0
                var rightWeight = 1.0
                if (inputChannels >= 3) {
                    val center = samples[base + 2].toDouble() * 0.707
                    leftSum += center; rightSum += center
                    leftWeight += 0.707; rightWeight += 0.707
                }
                if (inputChannels >= 4) {
                    val lowFrequency = samples[base + 3].toDouble() * 0.25
                    leftSum += lowFrequency; rightSum += lowFrequency
                    leftWeight += 0.25; rightWeight += 0.25
                }
                if (inputChannels >= 5) { leftSum += samples[base + 4].toDouble() * 0.707; leftWeight += 0.707 }
                if (inputChannels >= 6) { rightSum += samples[base + 5].toDouble() * 0.707; rightWeight += 0.707 }
                if (inputChannels >= 7) { leftSum += samples[base + 6].toDouble() * 0.5; leftWeight += 0.5 }
                if (inputChannels >= 8) { rightSum += samples[base + 7].toDouble() * 0.5; rightWeight += 0.5 }
                output.putShort((leftSum / leftWeight).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                output.putShort((rightSum / rightWeight).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        return output.array()
    }

    private fun validateAudioOnlyOutput(file: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackTypes = (0 until extractor.trackCount).map { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
            }
            require(trackTypes.any { it.equals(AAC_MIME, true) } && trackTypes.none { it.startsWith("video/", true) }) {
                "The converted file isn't a valid audio-only AAC/M4A file."
            }
        } finally {
            extractor.release()
        }
    }

    private fun resamplePcm16(data: ByteArray, channels: Int, inputRate: Int, outputRate: Int): ByteArray {
        require(inputRate > 0 && outputRate > 0 && data.size % (channels * 2) == 0) {
            "Decoded audio has an invalid sample rate or frame layout."
        }
        if (inputRate == outputRate || data.isEmpty()) return data
        val input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = ShortArray(input.remaining()).also { input.get(it) }
        val inputFrames = samples.size / channels
        val outputFrames = ((inputFrames.toLong() * outputRate + inputRate - 1L) / inputRate)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val output = ByteBuffer.allocate(outputFrames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (frame in 0 until outputFrames) {
            val sourcePosition = frame.toDouble() * inputRate / outputRate
            val leftFrame = sourcePosition.toInt().coerceAtMost(inputFrames - 1)
            val rightFrame = (leftFrame + 1).coerceAtMost(inputFrames - 1)
            val fraction = sourcePosition - leftFrame
            for (channel in 0 until channels) {
                val first = samples[leftFrame * channels + channel].toDouble()
                val second = samples[rightFrame * channels + channel].toDouble()
                output.putShort((first + (second - first) * fraction).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            }
        }
        return output.array()
    }
}
