@file:Suppress("OPT_IN_USAGE", "OPT_IN_USAGE_ERROR", "OPT_IN_IS_NOT_ENABLED")

package com.aroet.espium.browser

import android.net.Uri
import java.util.Locale

internal data class DashManifestInfo(
    val durationUs: Long,
    val video: List<DashRepresentation>,
    val audio: List<DashRepresentation>,
    val isDynamic: Boolean = false,
    val minUpdatePeriodMs: Long = 5_000L,
    val periods: List<DashPeriodInfo> = emptyList(),
)

internal data class DashPeriodInfo(
    val startUs: Long,
    val durationUs: Long,
    val video: List<DashRepresentation>,
    val audio: List<DashRepresentation>,
)

/** Manifest-only parsing shared by browser prompts and the download pipeline. */
internal object BrowserManifestParser {
    private fun inferHeightFromBandwidth(bandwidth: Long): Int {
        return when {
            bandwidth >= 8_000_000L -> 2160
            bandwidth >= 4_500_000L -> 1440
            bandwidth >= 3_000_000L -> 1080
            bandwidth >= 1_500_000L -> 720
            bandwidth >= 700_000L -> 480
            bandwidth >= 350_000L -> 360
            bandwidth > 0L -> 240
            else -> 0
        }
    }

    fun parseHlsVariants(text: String, baseUrl: String, maxVariants: Int): List<HlsVariant> {
        val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val variants = mutableListOf<HlsVariant>()
        val nextUriByIndex = arrayOfNulls<String>(lines.size)
        var nextUri: String? = null
        for (index in lines.indices.reversed()) {
            if (!lines[index].startsWith('#')) nextUri = lines[index]
            nextUriByIndex[index] = nextUri
        }
        for (index in lines.indices) {
            val line = lines[index]
            if (!line.startsWith("#EXT-X-STREAM-INF:", true)) continue
            val attributes = parseHlsAttributes(line.substringAfter(':'))
            val variantUri = nextUriByIndex.getOrNull(index + 1) ?: continue
            val resolution = attributes["RESOLUTION"].orEmpty().lowercase(Locale.ROOT)
            val width = resolution.substringBefore('x').toIntOrNull()?.takeIf { it in 1..16_384 } ?: 0
            var height = resolution.substringAfter('x', "").toIntOrNull()?.takeIf { it in 1..16_384 } ?: 0
            val bandwidth = attributes["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                ?: attributes["BANDWIDTH"]?.toLongOrNull() ?: 0L
            if (height == 0 && bandwidth > 0L) {
                height = inferHeightFromBandwidth(bandwidth)
            }
            val resolutionLabel = formatHlsResolution(width, height)
            val label = when {
                resolutionLabel != null -> "$resolutionLabel · ${formatBitrate(bandwidth)}"
                bandwidth > 0 -> "${formatBitrate(bandwidth)}"
                else -> "Variant ${variants.size + 1}"
            }
            if (variants.size >= maxVariants) break
            variants += HlsVariant(
                url = resolveMediaUrl(baseUrl, variantUri),
                label = label,
                bandwidth = bandwidth,
                audioGroupId = attributes["AUDIO"],
                height = height,
                width = width,
            )
        }
        if (variants.isEmpty()) return listOf(HlsVariant(baseUrl, "Source playlist", 0L))
        return variants.sortedWith(compareByDescending<HlsVariant> { it.height }.thenByDescending { it.bandwidth })
    }

    fun parseHlsAudioVariants(text: String, baseUrl: String): List<HlsAudioVariant> {
        val groupBandwidths = mutableMapOf<String, Long>()
        text.lineSequence().map(String::trim)
            .filter { it.startsWith("#EXT-X-STREAM-INF:", true) }
            .forEach { line ->
                val attributes = parseHlsAttributes(line.substringAfter(':'))
                val audioGroup = attributes["AUDIO"] ?: return@forEach
                val bw = attributes["BANDWIDTH"]?.toLongOrNull()
                    ?: attributes["AVERAGE-BANDWIDTH"]?.toLongOrNull() ?: return@forEach
                val current = groupBandwidths[audioGroup]
                if (current == null || bw < current) {
                    groupBandwidths[audioGroup] = bw
                }
            }

        return text.lineSequence().map(String::trim)
            .filter { it.startsWith("#EXT-X-MEDIA:", true) }
            .mapNotNull { line ->
                val attributes = parseHlsAttributes(line.substringAfter(':'))
                if (!attributes["TYPE"].equals("AUDIO", true)) return@mapNotNull null
                val uri = attributes["URI"] ?: return@mapNotNull null
                val name = attributes["NAME"].orEmpty().ifBlank { "Audio" }
                val language = attributes["LANGUAGE"].orEmpty()
                val channels = attributes["CHANNELS"]?.substringBefore('/')
                val bitrate = Regex("(\\d+)\\s?kbps", RegexOption.IGNORE_CASE).find(name)?.groupValues?.getOrNull(1)
                val groupId = attributes["GROUP-ID"].orEmpty()
                val fallbackBw = groupBandwidths[groupId]?.takeIf { it > 0L } ?: 128_000L
                val bandwidth = attributes["BANDWIDTH"]?.toLongOrNull()
                    ?: attributes["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                    ?: bitrate?.toLongOrNull()?.times(1_000L)
                    ?: fallbackBw
                val label = buildList {
                    add(name)
                    if (language.isNotBlank() && !name.contains(language, true)) add(language)
                    if (channels != null) add("$channels ch")
                    if (bitrate != null && !name.contains("$bitrate kbps", ignoreCase = true)) add("$bitrate kbps")
                }.joinToString(" · ")
                HlsAudioVariant(
                    url = resolveMediaUrl(baseUrl, uri),
                    groupId = groupId,
                    label = label,
                    isDefault = attributes["DEFAULT"].equals("YES", true),
                    bandwidth = bandwidth,
                )
            }
            .distinctBy { it.groupId to it.url }
            .toList()
    }

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun parseDashManifestModel(
        text: String,
        manifestUrl: String,
    ): androidx.media3.exoplayer.dash.manifest.DashManifest {
        return androidx.media3.exoplayer.dash.manifest.DashManifestParser()
            .parse(Uri.parse(manifestUrl), text.byteInputStream())
    }

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun parseDashManifest(text: String, manifestUrl: String, maxPeriods: Int, maxSegments: Int): DashManifestInfo =
        parseDashManifest(parseDashManifestModel(text, manifestUrl), System.currentTimeMillis() * 1_000L, maxPeriods, maxSegments)

    fun parseDashUtcInstantMillis(value: String): Long {
        val text = value.trim()
        val instant = runCatching { java.time.Instant.parse(text) }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(text).toInstant() }.getOrNull()
            ?: runCatching {
                java.time.ZonedDateTime.parse(text, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            }.getOrNull()
            ?: throw IllegalArgumentException("DASH UTC timing value isn't a valid ISO or HTTP date.")
        return instant.toEpochMilli()
    }

    fun currentDashTimeUs(clockOffsetUs: Long): Long = try {
        Math.addExact(Math.multiplyExact(System.currentTimeMillis(), 1_000L), clockOffsetUs)
    } catch (_: ArithmeticException) {
        throw IllegalArgumentException("DASH presentation clock is out of range.")
    }

    fun dashReferenceFromPlan(
        plan: org.json.JSONObject,
        key: String,
        representationId: String,
        isVideo: Boolean,
    ): DashRepresentation? {
        val saved = plan.optJSONObject(key) ?: return null
        val mimeType = saved.optString("mimeType").takeIf(String::isNotBlank) ?: return null
        return DashRepresentation(
            id = saved.optString("id").ifBlank { representationId },
            label = "",
            bandwidth = saved.optLong("bandwidth").coerceAtLeast(0L),
            height = saved.optInt("height").coerceAtLeast(0),
            isVideo = isVideo,
            mimeType = mimeType,
            baseUrl = "",
            resources = emptyList(),
            codecs = saved.optString("codecs"),
            language = saved.optString("language"),
            channelCount = saved.optInt("channelCount").coerceAtLeast(0),
        )
    }

    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun parseDashManifest(
        manifest: androidx.media3.exoplayer.dash.manifest.DashManifest,
        nowUnixTimeUs: Long,
        maxPeriods: Int,
        maxSegments: Int,
    ): DashManifestInfo {
        require(manifest.periodCount > 0) { "DASH MPD contains no Period elements." }
        require(manifest.periodCount <= maxPeriods) { "DASH MPD contains too many Periods to join safely." }
        if (manifest.dynamic) {
            require(manifest.availabilityStartTimeMs != androidx.media3.common.C.TIME_UNSET) {
                "Dynamic DASH MPD is missing availabilityStartTime and can't be recorded safely."
            }
        }
        val durationUs = if (manifest.durationMs == androidx.media3.common.C.TIME_UNSET) {
            androidx.media3.common.C.TIME_UNSET
        } else try { Math.multiplyExact(manifest.durationMs, 1_000L) }
        catch (_: ArithmeticException) { throw IllegalArgumentException("DASH presentation duration is too large.") }
        fun representations(periodIndex: Int, trackType: Int, video: Boolean): List<DashRepresentation> {
            val period = manifest.getPeriod(periodIndex)
            require(period.startMs >= 0L && period.startMs != androidx.media3.common.C.TIME_UNSET) {
                "DASH Period ${periodIndex + 1} is missing a valid start time."
            }
            val periodStartUs = try { Math.multiplyExact(period.startMs, 1_000L) }
            catch (_: ArithmeticException) { throw IllegalArgumentException("DASH Period start time is too large.") }
            val periodDurationMs = manifest.getPeriodDurationMs(periodIndex).takeIf { it > 0L }
                ?: if (periodIndex == manifest.periodCount - 1 && manifest.durationMs != androidx.media3.common.C.TIME_UNSET) {
                    manifest.durationMs - period.startMs
                } else androidx.media3.common.C.TIME_UNSET
            val periodDurationUs = if (periodDurationMs == androidx.media3.common.C.TIME_UNSET) {
                androidx.media3.common.C.TIME_UNSET
            } else try { Math.multiplyExact(periodDurationMs, 1_000L) }
            catch (_: ArithmeticException) { throw IllegalArgumentException("DASH Period duration is too large.") }
            if (!manifest.dynamic) require(periodDurationUs > 0L && periodDurationUs != androidx.media3.common.C.TIME_UNSET) {
                "DASH Period ${periodIndex + 1} is missing a bounded duration."
            }
            val parsed = period.adaptationSets.filter { it.type == trackType }.flatMap { adaptation ->
                adaptation.representations.mapNotNull { representation ->
                    val format = representation.format
                    val mime = format.sampleMimeType.orEmpty()
                    if ((video && !mime.startsWith("video/")) || (!video && !mime.startsWith("audio/"))) return@mapNotNull null
                    val stableIdentity = listOf(
                        mime,
                        format.codecs.orEmpty(),
                        format.width.toString(),
                        format.height.toString(),
                        format.bitrate.toString(),
                        format.language.orEmpty(),
                        format.channelCount.toString(),
                        format.sampleRate.toString(),
                        format.label.orEmpty(),
                        format.roleFlags.toString(),
                        format.selectionFlags.toString(),
                    ).joinToString("|")
                    val id = format.id?.takeIf(String::isNotBlank) ?: run {
                        val digest = java.security.MessageDigest.getInstance("SHA-256")
                            .digest(stableIdentity.toByteArray(Charsets.UTF_8))
                        "auto:" + digest.take(10).joinToString("") { byte ->
                            "%02x".format(Locale.ROOT, byte.toInt() and 0xff)
                        }
                    }
                    val bandwidth = format.bitrate.coerceAtLeast(0).toLong()
                    val label = if (video) {
                        val resolution = format.height.takeIf { it > 0 }?.let { "${it}p · " }.orEmpty()
                        resolution + formatBitrate(bandwidth)
                    } else {
                        "${formatBitrate(bandwidth)} · ${mime.substringAfter('/') .uppercase()}"
                    }
                    val baseUrl = representation.baseUrls.firstOrNull()?.url
                        ?: throw IllegalArgumentException("DASH representation has no BaseURL")
                    val resources = mutableListOf<MediaResource>()
                    var indexResource: MediaResource? = null
                    representation.getInitializationUri()?.let { init ->
                        resources += MediaResource(
                            url = init.resolveUriString(baseUrl),
                            rangeStart = init.start.takeIf { init.length > 0L },
                            rangeLength = init.length.takeIf { it > 0L },
                        )
                    }
                    val index = representation.getIndex()
                    if (index == null) {
                        val indexUri = representation.getIndexUri()
                        if (indexUri != null) {
                            require(indexUri.length > 0L) {
                                "DASH SIDX index doesn't declare a bounded byte range."
                            }
                            indexResource = MediaResource(
                                url = indexUri.resolveUriString(baseUrl),
                                rangeStart = indexUri.start,
                                rangeLength = indexUri.length,
                            )
                        } else {
                            require(!manifest.dynamic) {
                                "Live DASH SegmentBase needs a refreshable SIDX byte range; this presentation has none."
                            }
                            // Without an index range, SegmentBase describes a complete single-file resource.
                            // Its initialization bytes are already part of that MP4; don't concatenate a
                            // second copy of the initialization range in front of the complete file.
                            resources.clear()
                            resources += MediaResource(baseUrl)
                        }
                    } else {
                        val count = if (manifest.dynamic) index.getAvailableSegmentCount(periodDurationUs, nowUnixTimeUs)
                            else index.getSegmentCount(periodDurationUs)
                        require(count in (if (manifest.dynamic) 0L else 1L)..maxSegments.toLong()) {
                            "DASH segment index is missing or too large"
                        }
                        val first = if (manifest.dynamic) index.getFirstAvailableSegmentNum(periodDurationUs, nowUnixTimeUs)
                            else index.getFirstSegmentNum()
                        val endExclusive = try { Math.addExact(first, count) }
                        catch (_: ArithmeticException) { throw IllegalArgumentException("DASH segment numbering is too large.") }
                        require(first >= 0L && endExclusive >= first) { "DASH segment numbering is invalid." }
                        for (segmentNumber in first until endExclusive) {
                            val segment = index.getSegmentUrl(segmentNumber)
                            val localPresentationTimeUs = index.getTimeUs(segmentNumber)
                            val segmentDurationUs = index.getDurationUs(segmentNumber, periodDurationUs)
                            if (manifest.dynamic) require(localPresentationTimeUs >= 0L && segmentDurationUs > 0L) {
                                "Live DASH segment timestamps or durations are invalid."
                            }
                            val presentationTimeUs = if (manifest.dynamic) try {
                                Math.addExact(periodStartUs, localPresentationTimeUs)
                            } catch (_: ArithmeticException) {
                                throw IllegalArgumentException("Live DASH segment timeline is too long.")
                            } else localPresentationTimeUs
                            val stableSequenceNumber = if (manifest.dynamic && manifest.periodCount > 1) try {
                                Math.addExact(presentationTimeUs, segmentDurationUs)
                            } catch (_: ArithmeticException) {
                                throw IllegalArgumentException("Live DASH segment timeline is too long.")
                            } else segmentNumber
                            resources += MediaResource(
                                url = segment.resolveUriString(baseUrl),
                                rangeStart = segment.start.takeIf { segment.length > 0L },
                                rangeLength = segment.length.takeIf { it > 0L },
                                sequenceNumber = stableSequenceNumber,
                                presentationTimeUs = presentationTimeUs,
                                durationUs = segmentDurationUs,
                            )
                        }
                    }
                    if (index != null && representation.getIndexUri() == null) {
                        val init = resources.firstOrNull { it.sequenceNumber == null }
                        val onlyMediaResource = resources.filter { it.sequenceNumber != null }.singleOrNull()
                        if (init != null && onlyMediaResource != null && init.url == onlyMediaResource.url &&
                            (onlyMediaResource.rangeStart ?: 0L) == 0L) {
                            // Media3 represents a plain SegmentBase file as one full-object segment;
                            // fetching its initialization range separately would duplicate the header.
                            resources.remove(init)
                        }
                    }
                    if (resources.isEmpty() && indexResource == null && !manifest.dynamic) {
                        throw IllegalArgumentException("DASH representation has no media segments")
                    }
                    if (manifest.dynamic) require(resources.any { it.sequenceNumber == null }) {
                        "Live DASH representation has no initialization section and can't be recorded safely."
                    }
                    if (manifest.dynamic) {
                        val initialization = resources.firstOrNull { it.sequenceNumber == null }
                        for (resourceIndex in resources.indices) {
                            val resource = resources[resourceIndex]
                            if (resource.sequenceNumber != null) {
                                resources[resourceIndex] = resource.copy(initializationResource = initialization)
                            }
                        }
                    }
                    DashRepresentation(
                        id, label, bandwidth, format.height.coerceAtLeast(0), video, mime, baseUrl,
                        resources, indexResource, periodStartUs, manifest.dynamic,
                        format.codecs.orEmpty(), format.language.orEmpty(), representation.presentationTimeOffsetUs,
                        format.channelCount,
                    )
                }
            }
            require(parsed.map { it.id }.distinct().size == parsed.size) {
                "DASH contains duplicate or indistinguishable ${if (video) "video" else "audio"} representations that can't be selected safely."
            }
            return parsed.sortedWith(
                compareByDescending<DashRepresentation> { if (video) it.height else 0 }
                    .thenByDescending { it.bandwidth },
            )
        }
        val parsedPeriods = (0 until manifest.periodCount).map { periodIndex ->
            val period = manifest.getPeriod(periodIndex)
            val video = representations(periodIndex, androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
            val audio = representations(periodIndex, androidx.media3.common.C.TRACK_TYPE_AUDIO, false)
            require(video.isNotEmpty() || audio.isNotEmpty()) {
                "DASH Period ${periodIndex + 1} contains no downloadable audio or video representations."
            }
            val periodDurationMs = manifest.getPeriodDurationMs(periodIndex).takeIf { it > 0L }
                ?: if (periodIndex == manifest.periodCount - 1 && manifest.durationMs != androidx.media3.common.C.TIME_UNSET) {
                    manifest.durationMs - period.startMs
                } else androidx.media3.common.C.TIME_UNSET
            DashPeriodInfo(
                try { Math.multiplyExact(period.startMs, 1_000L) }
                catch (_: ArithmeticException) { throw IllegalArgumentException("DASH Period start time is too large.") },
                if (periodDurationMs == androidx.media3.common.C.TIME_UNSET) androidx.media3.common.C.TIME_UNSET
                else try { Math.multiplyExact(periodDurationMs, 1_000L) }
                catch (_: ArithmeticException) { throw IllegalArgumentException("DASH Period duration is too large.") },
                video,
                audio,
            )
        }
        val periods = parsedPeriods.mapIndexed { index, period ->
            if (period.durationUs != androidx.media3.common.C.TIME_UNSET || index == parsedPeriods.lastIndex) return@mapIndexed period
            val nextStartUs = parsedPeriods[index + 1].startUs
            val inferredDurationUs = try { Math.subtractExact(nextStartUs, period.startUs) }
            catch (_: ArithmeticException) { throw IllegalArgumentException("DASH Period timeline is too long.") }
            require(inferredDurationUs > 0L) { "DASH Period ${index + 1} has an invalid duration." }
            period.copy(durationUs = inferredDurationUs)
        }
        periods.zipWithNext().forEachIndexed { index, (current, next) ->
            val endUs = try { Math.addExact(current.startUs, current.durationUs) }
                catch (_: ArithmeticException) { throw IllegalArgumentException("DASH Period timeline is too large.") }
            require(next.startUs >= endUs) {
                "DASH Periods overlap or have an invalid timestamp order; they can't be joined safely."
            }
            require(next.startUs > current.startUs) { "DASH Period ${index + 2} has an invalid start time." }
        }
        val video = periods.first().video
        val audio = periods.first().audio
        return DashManifestInfo(
            durationUs, video, audio, manifest.dynamic,
            manifest.minUpdatePeriodMs.takeIf { it > 0L && it != androidx.media3.common.C.TIME_UNSET } ?: 5_000L,
            periods,
        )
    }

    fun parseHlsAttributes(value: String): Map<String, String> {
        val regex = Regex("([A-Z0-9-]+)=(\\\"[^\\\"]*\\\"|[^,]*)", RegexOption.IGNORE_CASE)
        return regex.findAll(value).associate { match ->
            match.groupValues[1].uppercase() to match.groupValues[2].trim().trim('"')
        }
    }

    fun resolveMediaUrl(baseUrl: String, reference: String): String {
        val trimmedRef = reference.trim()
        if (trimmedRef.startsWith("http://", ignoreCase = true) || trimmedRef.startsWith("https://", ignoreCase = true)) {
            return trimmedRef
        }
        return runCatching {
            java.net.URI(baseUrl).resolve(trimmedRef).toString()
        }.getOrElse {
            runCatching {
                val androidUri = Uri.parse(baseUrl)
                val refUri = Uri.parse(trimmedRef)
                if (refUri.isAbsolute) trimmedRef
                else {
                    val scheme = androidUri.scheme ?: "https"
                    val authority = androidUri.encodedAuthority ?: ""
                    val path = androidUri.path ?: ""
                    if (trimmedRef.startsWith("//")) {
                        "$scheme:$trimmedRef"
                    } else if (trimmedRef.startsWith("/")) {
                        "$scheme://$authority$trimmedRef"
                    } else {
                        val dir = if (path.contains('/')) path.substringBeforeLast('/') + "/" else "/"
                        "$scheme://$authority$dir$trimmedRef"
                    }
                }
            }.getOrDefault(trimmedRef)
        }
    }

    fun formatBitrate(bitsPerSecond: Long): String = when {
        bitsPerSecond <= 0L -> "bitrate unknown"
        bitsPerSecond >= 1_000_000L -> String.format(Locale.ROOT, "%.1f Mbps", bitsPerSecond / 1_000_000.0)
        else -> "${bitsPerSecond / 1000L} kbps"
    }

    fun formatHlsResolution(width: Int, height: Int): String? {
        val validWidth = width.takeIf { it > 0 }
        val validHeight = height.takeIf { it > 0 }
        return when {
            validWidth != null && validHeight != null && validWidth < validHeight -> "${validWidth}×$validHeight"
            validHeight != null -> "${validHeight}p"
            else -> null
        }
    }

}
