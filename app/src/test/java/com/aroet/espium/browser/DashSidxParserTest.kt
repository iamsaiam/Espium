package com.aroet.espium.browser

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class DashSidxParserTest {
    @Test
    fun parsesVersionZeroOffsetsAndSegmentDurations() {
        val index = DashSidxParser.parse(sidx(version = 0, firstOffset = 10), absoluteRangeStart = 100)
        assertEquals(0, index.version)
        assertEquals(1_000L, index.timescale)
        assertEquals(25L, index.earliestPresentationTime)
        assertEquals(1, index.references.size)
        assertEquals(154L, index.references.single().byteStart)
        assertEquals(256L, index.references.single().byteLength)
        assertEquals(6_000L, index.references.single().duration)
        assertTrue(index.references.single().startsWithSap)
    }

    @Test
    fun parsesVersionOneSixtyFourBitTimingAndOffsets() {
        val index = DashSidxParser.parse(
            sidx(version = 1, firstOffset = 32, earliest = 0x1_0000_0001L),
            absoluteRangeStart = 200,
        )
        assertEquals(1, index.version)
        assertEquals(0x1_0000_0001L, index.earliestPresentationTime)
        assertEquals(284L, index.references.single().byteStart)
    }

    @Test
    fun discoversExtendedSizeSidxAfterAnotherBox() {
        val bytes = sidx(version = 1, firstOffset = 4, extendedSize = true, leadingFreeBox = true)
        val index = DashSidxParser.parse(bytes, absoluteRangeStart = 50)
        assertEquals(1, index.version)
        assertEquals(50L + 8L + 60L + 4L, index.references.single().byteStart)
    }

    @Test
    fun rejectsInvalidHierarchyTruncationAndRangeResponses() {
        assertEquals(1, DashSidxParser.parse(sidx(version = 0, firstOffset = 0, hierarchical = true), 0).references.single().referenceType)
        assertThrows(IllegalArgumentException::class.java) { DashSidxParser.parse(byteArrayOf(1, 2, 3), 0) }
        assertThrows(IllegalArgumentException::class.java) {
            DashSidxParser.validateRangeResponse(200, "bytes 0-43/100", 0, 44)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DashSidxParser.validateRangeResponse(206, "bytes 1-44/100", 0, 44)
        }
        DashSidxParser.validateRangeResponse(206, "bytes 100-143/200", 100, 44)
    }

    @Test
    fun recursivelyResolvesHierarchicalReferencesAndKeepsLeafByteRangesOrdered() = runBlocking {
        val rootBytes = sidx(version = 0, firstOffset = 0, hierarchical = true, referenceSize = 44)
        val childBytes = sidx(version = 0, firstOffset = 0, referenceSize = 96)
        val root = DashSidxParser.parse(rootBytes, absoluteRangeStart = 0)
        val leaves = DashSidxResolver.resolve(root) { reference ->
            assertEquals(44L, reference.byteStart)
            assertEquals(44L, reference.byteLength)
            DashSidxParser.parse(childBytes, absoluteRangeStart = reference.byteStart)
        }
        assertEquals(1, leaves.size)
        assertEquals(0, leaves.single().referenceType)
        assertEquals(88L, leaves.single().byteStart)
        assertEquals(96L, leaves.single().byteLength)
    }

    @Test
    fun resolvesHierarchicalLiveSidxOntoAnAbsolutePeriodTimeline() = runBlocking {
        val root = DashSidxParser.parse(
            sidx(version = 0, firstOffset = 0, earliest = 0, hierarchical = true, referenceSize = 44),
            absoluteRangeStart = 0,
        )
        val timed = DashSidxResolver.resolveTimed(root, presentationOffsetUs = 12_000_000L) { reference ->
            DashSidxParser.parse(
                sidx(version = 0, firstOffset = 0, earliest = 0, referenceSize = 96),
                absoluteRangeStart = reference.byteStart,
            )
        }

        assertEquals(1, timed.size)
        assertEquals(12_000_000L, timed.single().presentationTimeUs)
        assertEquals(6_000_000L, timed.single().durationUs)
        assertEquals(88L, timed.single().reference.byteStart)
    }

    private fun sidx(
        version: Int,
        firstOffset: Long,
        earliest: Long = 25,
        hierarchical: Boolean = false,
        extendedSize: Boolean = false,
        leadingFreeBox: Boolean = false,
        referenceSize: Int = 256,
    ): ByteArray {
        val baseSize = if (version == 0) 44 else 52
        val boxSize = baseSize + if (extendedSize) 8 else 0
        val leadingSize = if (leadingFreeBox) 8 else 0
        return ByteBuffer.allocate(leadingSize + boxSize).order(ByteOrder.BIG_ENDIAN).apply {
            if (leadingFreeBox) {
                putInt(8)
                put("free".toByteArray(Charsets.US_ASCII))
            }
            if (extendedSize) {
                putInt(1)
                put("sidx".toByteArray(Charsets.US_ASCII))
                putLong(boxSize.toLong())
            } else {
                putInt(boxSize)
                put("sidx".toByteArray(Charsets.US_ASCII))
            }
            putInt(version shl 24)
            putInt(1) // reference ID
            putInt(1_000) // timescale
            if (version == 0) {
                putInt(earliest.toInt())
                putInt(firstOffset.toInt())
            } else {
                putLong(earliest)
                putLong(firstOffset)
            }
            putShort(0)
            putShort(1)
            val sizeAndType = referenceSize or (if (hierarchical) Int.MIN_VALUE else 0)
            putInt(sizeAndType)
            putInt(6_000)
            putInt(0x9000_0000.toInt()) // starts with SAP
        }.array()
    }
}
