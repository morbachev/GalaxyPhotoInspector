package com.morbee.galaxyphotoinspector.data.metadata

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MotionPhotoDiagnosticScannerTest {
    @Test
    fun readsStandardJpegApp1Xmp() {
        val xmp = "<x:xmpmeta>synthetic</x:xmpmeta>".encodeToByteArray()
        val jpeg = jpeg(app1(STANDARD_XMP_HEADER + xmp))

        val result = inspect(jpeg)

        assertArrayEquals(xmp, result.standardXmp)
        assertEquals(1, result.standardXmpCount)
    }

    @Test
    fun jpegWithoutApp1HasNoXmp() {
        val result = inspect(jpeg(segment(0xe0, "jfif".encodeToByteArray())))

        assertNull(result.standardXmp)
        assertEquals(0, result.standardXmpCount)
    }

    @Test
    fun multipleStandardApp1SegmentsUseFirstAndReportCount() {
        val first = "first".encodeToByteArray()
        val second = "second".encodeToByteArray()
        val result = inspect(
            jpeg(
                app1(STANDARD_XMP_HEADER + first),
                app1(STANDARD_XMP_HEADER + second),
            )
        )

        assertArrayEquals(first, result.standardXmp)
        assertEquals(2, result.standardXmpCount)
    }

    @Test
    fun malformedApp1LengthFailsClosed() {
        val jpeg = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xe1.toByte(),
            0x00, 0x01,
            0xff.toByte(), 0xd9.toByte(),
        )

        assertNull(inspect(jpeg).standardXmp)
    }

    @Test
    fun truncatedJpegDoesNotReturnPartialXmp() {
        val complete = jpeg(app1(STANDARD_XMP_HEADER + "payload".encodeToByteArray()))
        val truncated = complete.copyOf(complete.size - 5)

        assertNull(inspect(truncated).standardXmp)
    }

    @Test
    fun segmentBoundaryImmediatelyBeforeApp1IsHandled() {
        val padding = ByteArray(1_023) { 0x41 }
        val xmp = "boundary".encodeToByteArray()
        val result = inspect(jpeg(segment(0xe2, padding), app1(STANDARD_XMP_HEADER + xmp)))

        assertArrayEquals(xmp, result.standardXmp)
    }

    @Test
    fun extendedXmpMarkerIsReportedButNotCombined() {
        val jpeg = jpeg(app1(EXTENDED_XMP_HEADER + ByteArray(64)))

        val result = inspect(jpeg)

        assertTrue(result.extendedXmpMarkerFound)
        assertNull(result.standardXmp)
    }

    @Test
    fun tailFtypIsFoundAndPlainTextIsNotEnough() {
        val withBox = ByteArray(256).also { box -> ftypBox().copyInto(box, 180) }
        val plainText = ByteArray(256).also { bytes ->
            "ftyp".encodeToByteArray().copyInto(bytes, 184)
        }

        assertEquals(180L, scanTail(withBox).ftypOffset)
        assertNull(scanTail(plainText).ftypOffset)
    }

    @Test
    fun noTailFtypReturnsNull() {
        assertNull(scanTail(ByteArray(512)).ftypOffset)
    }

    @Test
    fun ftypCrossingChunkBoundaryIsFound() {
        val boxOffset = TAIL_SCAN_CHUNK_BYTES - 6
        val bytes = ByteArray(TAIL_SCAN_CHUNK_BYTES + 128)
        ftypBox().copyInto(bytes, boxOffset)

        assertEquals(boxOffset.toLong(), scanTail(bytes).ftypOffset)
    }

    @Test
    fun zeroByteInputReturnsEmptyResults() {
        val reader = ByteArrayReader(ByteArray(0))

        assertNull(
            MotionPhotoDiagnosticScanner.inspectJpegXmp(reader, 0L).standardXmp
        )
        assertEquals(
            TailScanResult(0L, null),
            MotionPhotoDiagnosticScanner.scanTailForIsoBmff(reader, 0L),
        )
    }

    @Test
    fun largeFileTailScanIsBoundedToConfiguredMaximum() {
        val size = MAX_TAIL_SCAN_BYTES + 1_000_000L
        var smallestOffset = Long.MAX_VALUE
        val reader = DiagnosticRandomAccessReader { offset, count ->
            smallestOffset = minOf(smallestOffset, offset)
            ByteArray(count)
        }

        val result = MotionPhotoDiagnosticScanner.scanTailForIsoBmff(reader, size)

        assertEquals(MAX_TAIL_SCAN_BYTES, result.scannedBytes)
        assertTrue(smallestOffset >= size - MAX_TAIL_SCAN_BYTES)
    }

    @Test
    fun cancellationCheckpointStopsTailScan() {
        var checkpoints = 0
        val reader = ByteArrayReader(ByteArray(TAIL_SCAN_CHUNK_BYTES * 3))

        try {
            MotionPhotoDiagnosticScanner.scanTailForIsoBmff(
                reader,
                reader.bytes.size.toLong(),
            ) {
                checkpoints++
                if (checkpoints == 3) throw CancellationException("synthetic cancellation")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(3, checkpoints)
        }
    }

    @Test
    fun cancellationCheckpointStopsMalformedJpegMarkerSearch() {
        var checkpoints = 0
        val bytes = byteArrayOf(0xff.toByte(), 0xd8.toByte()) + ByteArray(32_768)
        val reader = ByteArrayReader(bytes)

        try {
            MotionPhotoDiagnosticScanner.inspectJpegXmp(reader, bytes.size.toLong()) {
                checkpoints++
                if (checkpoints == 4) throw CancellationException("synthetic cancellation")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(4, checkpoints)
        }
    }

    private fun inspect(bytes: ByteArray): JpegXmpInspection =
        MotionPhotoDiagnosticScanner.inspectJpegXmp(
            ByteArrayReader(bytes),
            bytes.size.toLong(),
        )

    private fun scanTail(bytes: ByteArray): TailScanResult =
        MotionPhotoDiagnosticScanner.scanTailForIsoBmff(
            ByteArrayReader(bytes),
            bytes.size.toLong(),
        )
}

private class ByteArrayReader(val bytes: ByteArray) : DiagnosticRandomAccessReader {
    override fun readAt(offset: Long, byteCount: Int): ByteArray? {
        if (offset < 0L || offset >= bytes.size || byteCount <= 0) return null
        val start = offset.toInt()
        return bytes.copyOfRange(start, minOf(bytes.size, start + byteCount))
    }
}

private fun jpeg(vararg segments: ByteArray): ByteArray =
    byteArrayOf(0xff.toByte(), 0xd8.toByte()) +
        segments.fold(ByteArray(0)) { all, segment -> all + segment } +
        byteArrayOf(0xff.toByte(), 0xd9.toByte())

private fun app1(payload: ByteArray): ByteArray = segment(0xe1, payload)

private fun segment(marker: Int, payload: ByteArray): ByteArray {
    val length = payload.size + 2
    require(length <= 0xffff)
    return byteArrayOf(
        0xff.toByte(),
        marker.toByte(),
        ((length ushr 8) and 0xff).toByte(),
        (length and 0xff).toByte(),
    ) + payload
}

private fun ftypBox(): ByteArray = byteArrayOf(
    0x00, 0x00, 0x00, 0x10,
    'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
    'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
    0x00, 0x00, 0x00, 0x00,
)

private val STANDARD_XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray()
private val EXTENDED_XMP_HEADER =
    "http://ns.adobe.com/xmp/extension/\u0000".encodeToByteArray()
