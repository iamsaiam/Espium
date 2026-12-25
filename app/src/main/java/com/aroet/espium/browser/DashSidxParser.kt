package com.aroet.espium.browser

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class DashSidxReference(
    val byteStart: Long,
    val byteLength: Long,
    val duration: Long,
    val startsWithSap: Boolean,
    val referenceType: Int = 0,
)

internal data class DashSidxIndex(
    val version: Int,
    val timescale: Long,
    val earliestPresentationTime: Long,
    val references: List<DashSidxReference>,
)

internal data class DashSidxTimedReference(
    val reference: DashSidxReference,
    val presentationTimeUs: Long,
    val durationUs: Long,
)

/** Bounded parser for ISO BMFF SIDX boxes returned by a validated HTTP byte-range request. */
internal object DashSidxParser {
    private const val MAX_REFERENCES = 30_000
    private const val MAX_INDEX_BYTES = 2 * 1024 * 1024

    fun validateRangeResponse(statusCode: Int, contentRange: String?, start: Long, length: Long) {
        require(statusCode == 206) { "DASH SIDX requires HTTP 206 Partial Content; the server didn't honor the requested byte range." }
        require(start >= 0L && length > 0L) { "Invalid DASH SIDX byte range" }
        val expectedEnd = try { Math.addExact(start, length - 1L) } catch (_: ArithmeticException) {
            throw IllegalArgumentException("DASH SIDX byte range is too large")
        }
        val match = Regex("bytes\\s+(\\d+)-(\\d+)/(?:\\d+|\\*)", RegexOption.IGNORE_CASE)
            .matchEntire(contentRange.orEmpty().trim())
            ?: throw IllegalArgumentException("DASH server returned HTTP 206 without a valid Content-Range")
        val actualStart = match.groupValues[1].toLongOrNull()
        val actualEnd = match.groupValues[2].toLongOrNull()
        require(actualStart == start && actualEnd == expectedEnd) {
            "DASH server returned a different or incomplete SIDX byte range."
        }
    }

    fun parse(bytes: ByteArray, absoluteRangeStart: Long): DashSidxIndex {
        require(bytes.isNotEmpty() && bytes.size <= MAX_INDEX_BYTES) { "DASH SIDX response is empty or too large" }
        require(absoluteRangeStart >= 0L) { "Invalid DASH SIDX byte offset" }
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        var sidxOffset = -1
        var sidxSize = 0L
        var cursor = 0
        while (cursor + 8 <= data.limit()) {
            val boxStart = cursor
            val shortSize = uint32(data.getInt(cursor))
            val type = String(bytes, cursor + 4, 4, Charsets.US_ASCII)
            val boxSize: Long
            when (shortSize) {
                0L -> throw IllegalArgumentException("DASH SIDX response contains an unbounded box")
                1L -> {
                    require(cursor + 16 <= data.limit()) { "Truncated DASH extended-size box" }
                    val extendedSize = data.getLong(cursor + 8)
                    require(extendedSize >= 16L) { "Invalid DASH extended-size box" }
                    boxSize = extendedSize
                }
                else -> {
                    require(shortSize >= 8L) { "Invalid DASH box size" }
                    boxSize = shortSize
                }
            }
            require(boxSize <= data.limit().toLong() - cursor) { "DASH SIDX response doesn't contain the complete box" }
            if (type == "sidx") {
                sidxOffset = boxStart
                sidxSize = boxSize
                break
            }
            cursor = (cursor.toLong() + boxSize).toInt()
        }
        require(sidxOffset >= 0) { "DASH byte-range index contains no SIDX box" }

        val headerBytes = if (uint32(data.getInt(sidxOffset)) == 1L) 16 else 8
        var position = sidxOffset + headerBytes
        require(position.toLong() + 12L <= sidxOffset + sidxSize) { "DASH SIDX header is truncated" }
        val versionAndFlags = uint32(data.getInt(position))
        val version = ((versionAndFlags ushr 24) and 0xff).toInt()
        require(version == 0 || version == 1) { "DASH SIDX version $version isn't supported" }
        val minimumBoxSize = headerBytes.toLong() + if (version == 0) 24L else 32L
        require(sidxSize >= minimumBoxSize) { "DASH SIDX header is truncated" }
        position += 4
        position += 4 // reference_ID
        val timescale = uint32(data.getInt(position)); position += 4
        require(timescale > 0L) { "DASH SIDX has an invalid timescale" }
        val earliest: Long
        val firstOffset: Long
        if (version == 0) {
            earliest = uint32(data.getInt(position)); position += 4
            firstOffset = uint32(data.getInt(position)); position += 4
        } else {
            earliest = data.getLong(position); position += 8
            firstOffset = data.getLong(position); position += 8
            require(earliest >= 0L && firstOffset >= 0L) { "DASH SIDX uses an unsupported 64-bit offset" }
        }
        position += 2 // reserved
        val referenceCount = data.getShort(position).toInt() and 0xffff; position += 2
        require(referenceCount in 1..MAX_REFERENCES) { "DASH SIDX has no references or too many references" }
        require(position.toLong() + referenceCount.toLong() * 12L <= sidxOffset + sidxSize) {
            "DASH SIDX reference table is truncated"
        }

        var nextByte = try {
            Math.addExact(absoluteRangeStart, Math.addExact(sidxOffset.toLong(), Math.addExact(sidxSize, firstOffset)))
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("DASH SIDX media offset is too large")
        }
        val references = ArrayList<DashSidxReference>(referenceCount)
        repeat(referenceCount) {
            val typeAndSize = uint32(data.getInt(position)); position += 4
            val referenceType = (typeAndSize ushr 31).toInt()
            val size = typeAndSize and 0x7fff_ffffL
            val duration = uint32(data.getInt(position)); position += 4
            val sap = uint32(data.getInt(position)); position += 4
            require(size > 0L && duration > 0L) { "DASH SIDX contains an invalid media reference" }
            val endExclusive = try { Math.addExact(nextByte, size) } catch (_: ArithmeticException) {
                throw IllegalArgumentException("DASH SIDX media range is too large")
            }
            references += DashSidxReference(
                byteStart = nextByte,
                byteLength = size,
                duration = duration,
                startsWithSap = sap and 0x8000_0000L != 0L,
                referenceType = referenceType,
            )
            nextByte = endExclusive
        }
        return DashSidxIndex(version, timescale, earliest, references)
    }

    private fun uint32(value: Int): Long = Integer.toUnsignedLong(value)
}

/** Expands nested SIDX indexes while bounding recursion and total returned media references. */
internal object DashSidxResolver {
    private const val MAX_NESTING_DEPTH = 4
    private const val MAX_MEDIA_REFERENCES = 30_000

    suspend fun resolve(
        index: DashSidxIndex,
        fetchNestedIndex: suspend (DashSidxReference) -> DashSidxIndex,
    ): List<DashSidxReference> = resolve(index, 0, fetchNestedIndex)

    /** Resolves live reference trees onto one monotonic presentation timeline. */
    suspend fun resolveTimed(
        index: DashSidxIndex,
        presentationOffsetUs: Long,
        fetchNestedIndex: suspend (DashSidxReference) -> DashSidxIndex,
    ): List<DashSidxTimedReference> {
        require(index.timescale > 0L) { "DASH SIDX timeline is invalid." }
        val firstTimeUs = try {
            Math.addExact(presentationOffsetUs, toUs(index.earliestPresentationTime, index.timescale))
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("DASH SIDX presentation time is too large.")
        }
        require(firstTimeUs >= 0L) { "DASH SIDX starts before its MPD Period timeline." }
        return resolveTimed(index, 0, firstTimeUs, fetchNestedIndex)
    }

    private suspend fun resolveTimed(
        index: DashSidxIndex,
        depth: Int,
        startUs: Long,
        fetchNestedIndex: suspend (DashSidxReference) -> DashSidxIndex,
    ): List<DashSidxTimedReference> {
        require(depth <= MAX_NESTING_DEPTH) { "DASH SIDX nesting is deeper than the safe limit." }
        require(index.timescale > 0L) { "DASH SIDX has an invalid timescale." }
        val media = ArrayList<DashSidxTimedReference>()
        var cursorUs = startUs
        for (reference in index.references) {
            val parentDurationUs = toUs(reference.duration, index.timescale)
            require(parentDurationUs > 0L) { "DASH SIDX contains an invalid duration." }
            when (reference.referenceType) {
                0 -> {
                    media += DashSidxTimedReference(reference, cursorUs, parentDurationUs)
                    cursorUs = addTimeline(cursorUs, parentDurationUs)
                }
                1 -> {
                    require(depth < MAX_NESTING_DEPTH) { "DASH SIDX nesting is deeper than the safe limit." }
                    val child = fetchNestedIndex(reference)
                    // The parent reference carries this child's presentation interval. Use its
                    // start and durations in order; child earliestPresentationTime may use a
                    // different timescale or period-local origin.
                    val childItems = resolveTimed(child, depth + 1, cursorUs, fetchNestedIndex)
                    require(media.size + childItems.size <= MAX_MEDIA_REFERENCES) {
                        "DASH SIDX contains too many media references."
                    }
                    require(childItems.isNotEmpty()) { "Nested DASH SIDX contains no media references." }
                    val childDurationUs = childItems.fold(0L) { sum, item -> addTimeline(sum, item.durationUs) }
                    val durationDifference = if (childDurationUs >= parentDurationUs) {
                        childDurationUs - parentDurationUs
                    } else parentDurationUs - childDurationUs
                    require(durationDifference <= 1_000_000L) {
                        "Nested DASH SIDX timelines don't match their parent index."
                    }
                    media += childItems
                    cursorUs = addTimeline(cursorUs, parentDurationUs)
                }
                else -> throw IllegalArgumentException("DASH SIDX has an invalid reference type.")
            }
            require(media.size <= MAX_MEDIA_REFERENCES) { "DASH SIDX contains too many media references." }
        }
        return media
    }

    private fun toUs(value: Long, timescale: Long): Long {
        require(value >= 0L && timescale > 0L) { "DASH SIDX uses an invalid timestamp." }
        return try { Math.multiplyExact(value, 1_000_000L) / timescale }
        catch (_: ArithmeticException) { throw IllegalArgumentException("DASH SIDX timeline is too large.") }
    }

    private fun addTimeline(left: Long, right: Long): Long = try {
        Math.addExact(left, right)
    } catch (_: ArithmeticException) {
        throw IllegalArgumentException("DASH SIDX timeline is too long.")
    }

    private suspend fun resolve(
        index: DashSidxIndex,
        depth: Int,
        fetchNestedIndex: suspend (DashSidxReference) -> DashSidxIndex,
    ): List<DashSidxReference> {
        require(depth <= MAX_NESTING_DEPTH) { "DASH SIDX nesting is deeper than the safe limit." }
        val media = ArrayList<DashSidxReference>()
        for (reference in index.references) {
            when (reference.referenceType) {
                0 -> {
                    media += reference
                    require(media.size <= MAX_MEDIA_REFERENCES) { "DASH SIDX contains too many media references." }
                }
                1 -> {
                    require(depth < MAX_NESTING_DEPTH) { "DASH SIDX nesting is deeper than the safe limit." }
                    val child = fetchNestedIndex(reference)
                    media += resolve(child, depth + 1, fetchNestedIndex)
                    require(media.size <= MAX_MEDIA_REFERENCES) { "DASH SIDX contains too many media references." }
                }
                else -> throw IllegalArgumentException("DASH SIDX has an invalid reference type.")
            }
        }
        return media
    }
}
