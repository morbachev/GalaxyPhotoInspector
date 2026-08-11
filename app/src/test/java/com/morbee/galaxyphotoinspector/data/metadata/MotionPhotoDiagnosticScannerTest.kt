package com.morbee.galaxyphotoinspector.data.metadata

import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MotionPhotoDiagnosticScannerTest {
    @Test
    fun terminalJpegEnvelopeNeedsOnlySignatureAndLastMarker() {
        val bytes = jpeg(segment(0xe0, ByteArray(8_192)))
        val reader = EnvelopeCountingReader(bytes)

        val result = MotionPhotoDiagnosticScanner.inspectTerminalJpegEnvelope(
            reader = reader,
            fileSize = bytes.size.toLong(),
        )

        assertTrue(result.isJpeg)
        assertTrue(result.scanComplete)
        assertEquals(0L, result.bytesAfterEoi)
        assertEquals(2, reader.readCount)
        assertEquals(5L, reader.bytesRead)
    }

    @Test
    fun appendedJpegEnvelopeRequiresFullStructuralScan() {
        val bytes = jpeg() + byteArrayOf(1, 2, 3)

        val result = MotionPhotoDiagnosticScanner.inspectTerminalJpegEnvelope(
            reader = ByteArrayReader(bytes),
            fileSize = bytes.size.toLong(),
        )

        assertTrue(result.isJpeg)
        assertFalse(result.scanComplete)
        assertEquals("FULL_JPEG_SCAN_REQUIRED", result.issue)
    }

    @Test
    fun normalJpegSeparatesHeaderEntropyAndEoi() {
        val bytes = jpegWithEntropy(
            headerSegments = arrayOf(
                segment(0xe0, "JFIF\u0000synthetic".encodeToByteArray()),
                segment(0xdb, byteArrayOf(1, 2, 3)),
                segment(0xc4, byteArrayOf(4, 5, 6)),
                segment(0xc0, byteArrayOf(7, 8, 9)),
            ),
            entropy = byteArrayOf(1, 2, 3, 4),
        )

        val result = inspectStructure(bytes).evidence

        assertTrue(result.isJpeg)
        assertTrue(result.scanComplete)
        assertEquals(0L, result.bytesAfterEoi)
        assertTrue(result.segments.map { it.markerName }.containsAll(
            listOf("SOI", "APP0", "DQT", "DHT", "SOF0", "SOS", "EOI")
        ))
    }

    @Test
    fun exifApp1AndTiffHeaderAreReportedSeparatelyFromExifInterface() {
        val exif = "Exif\u0000\u0000".encodeToByteArray() +
            byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 0x2a, 0x00)

        val result = inspectStructure(jpeg(app1(exif))).evidence

        assertTrue(result.exifApp1Present)
        assertTrue(result.exifTiffHeaderPresent)
        assertTrue(result.segments.any { "EXIF_TIFF" in it.classifications })
    }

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
    fun app2ThroughApp15AreEnumeratedWithoutDumpingBodies() {
        val segments = (2..15).map { app ->
            segment(0xe0 + app, byteArrayOf(app.toByte(), 0x80.toByte(), 0x81.toByte()))
        }.toTypedArray()

        val evidence = inspectStructure(jpeg(*segments)).evidence

        assertTrue((2..15).all { app -> evidence.segments.any { it.markerName == "APP$app" } })
        assertTrue(evidence.segments.all { (it.prefixHex?.length ?: 0) <= 71 })
    }

    @Test
    fun unknownAppSignatureRemainsUnclassifiedAndBounded() {
        val payload = ByteArray(4_096) { 0x80.toByte() }

        val app = inspectStructure(jpeg(segment(0xe4, payload))).evidence.segments
            .first { it.markerName == "APP4" }

        assertTrue(app.classifications.isEmpty())
        assertNotNull(app.prefixHex)
        assertTrue(app.prefixHex!!.split(' ').size <= MAX_SEGMENT_PREFIX_BYTES)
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
    fun eoiImmediatelyAtEndHasNoPostEoiEvidence() {
        val result = inspectStructure(jpeg()).evidence

        assertEquals(2L, result.eoiOffset)
        assertEquals(0L, result.bytesAfterEoi)
        assertNull(result.postEoi)
    }

    @Test
    fun arbitraryNonFtypPostEoiDataIsReportedWithoutPromotion() {
        val appended = byteArrayOf(0x13, 0x37, 0x42, 0x24)
        val result = inspectStructure(jpeg() + appended).evidence

        assertEquals(appended.size.toLong(), result.bytesAfterEoi)
        assertEquals(appended.size.toLong(), result.postEoi?.lengthBytes)
        assertFalse(result.postEoi?.signatures.orEmpty().any { "FTYP" in it })
    }

    @Test
    fun printablePhotoEditorNameNeverProducesSlidingBoxLikeNoise() {
        val appended = byteArrayOf(0, 0, 0xa1.toByte(), 0x0b, 0x18, 0, 0, 0) +
            "PhotoEditor_Re_Edit_Data".encodeToByteArray()

        val signatures = inspectStructure(jpeg() + appended).evidence.postEoi?.signatures.orEmpty()

        assertFalse(signatures.any { it.startsWith("BOX_LIKE_") })
        assertFalse(signatures.any { it.contains("Phot") || it.contains("hoto") })
    }

    @Test
    fun postEoiKnownMagicIsReportedWithBoundedRelativeOffsets() {
        val appended = ByteArray(64).also { bytes ->
            byteArrayOf(0xff.toByte(), 0xd8.toByte()).copyInto(bytes, 8)
            byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04).copyInto(bytes, 32)
        }

        val post = inspectStructure(jpeg() + appended).evidence.postEoi

        assertTrue(post?.signatures.orEmpty().contains("JPEG_SOI@8"))
        assertTrue(post?.signatures.orEmpty().contains("ZIP_LOCAL_HEADER@32"))
        assertTrue(post?.signatures.orEmpty().size <= 32)
    }

    @Test
    fun entropyStuffingAndRestartMarkersAreNotMistakenForMetadata() {
        val entropy = byteArrayOf(
            0x11,
            0xff.toByte(), 0x00,
            0x22,
            0xff.toByte(), 0xd0.toByte(),
            0x33,
        )
        val result = inspectStructure(jpegWithEntropy(emptyArray(), entropy)).evidence

        assertTrue(result.scanComplete)
        assertEquals(0L, result.bytesAfterEoi)
        assertEquals(listOf("SOI", "SOS", "EOI"), result.segments.map { it.markerName })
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

    @Test
    fun veryLongFfRunChecksCancellationInsideMarkerFillLoop() {
        var checkpoints = 0
        val bytes = byteArrayOf(0xff.toByte(), 0xd8.toByte()) +
            ByteArray(64 * 1024) { 0xff.toByte() } + byteArrayOf(0xd9.toByte())

        try {
            MotionPhotoDiagnosticScanner.inspectJpegStructure(
                ByteArrayReader(bytes),
                bytes.size.toLong(),
            ) {
                checkpoints++
                if (checkpoints == 5) throw CancellationException("synthetic cancellation")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(5, checkpoints)
        }
    }

    @Test
    fun manyFtypCandidatesHitBoundedCandidateLimit() {
        val bytes = ByteArray(16 * 300)
        repeat(300) { index -> ftypBox().copyInto(bytes, index * 16) }

        val result = scanTail(bytes)

        assertTrue(result.candidateLimitReached)
    }

    @Test
    fun cancellationIsCheckedInsideSingleLargeTailChunk() {
        var checkpoints = 0
        val bytes = ByteArray(TAIL_SCAN_CHUNK_BYTES)

        try {
            MotionPhotoDiagnosticScanner.scanTailForIsoBmff(
                ByteArrayReader(bytes),
                bytes.size.toLong(),
            ) {
                checkpoints++
                if (checkpoints == 5) throw CancellationException("synthetic cancellation")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(5, checkpoints)
        }
    }

    @Test
    fun recordedSegmentOutputHasHardLimit() {
        val segments = Array(300) { segment(0xe2, byteArrayOf(0x80.toByte())) }

        val result = inspectStructure(jpeg(*segments)).evidence

        assertEquals(MAX_RECORDED_JPEG_SEGMENTS, result.segments.size)
        assertTrue(result.omittedSegmentCount > 0)
    }

    private fun inspect(bytes: ByteArray): JpegXmpInspection =
        MotionPhotoDiagnosticScanner.inspectJpegXmp(
            ByteArrayReader(bytes),
            bytes.size.toLong(),
        )

    private fun inspectStructure(bytes: ByteArray): JpegStructureScan =
        MotionPhotoDiagnosticScanner.inspectJpegStructure(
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

private class EnvelopeCountingReader(private val bytes: ByteArray) : DiagnosticRandomAccessReader {
    var readCount = 0
        private set
    var bytesRead = 0L
        private set

    override fun readAt(offset: Long, byteCount: Int): ByteArray? {
        readCount++
        if (offset < 0L || offset >= bytes.size || byteCount <= 0) return null
        val start = offset.toInt()
        return bytes.copyOfRange(start, minOf(bytes.size, start + byteCount)).also {
            bytesRead += it.size
        }
    }
}

private fun jpeg(vararg segments: ByteArray): ByteArray =
    byteArrayOf(0xff.toByte(), 0xd8.toByte()) +
        segments.fold(ByteArray(0)) { all, segment -> all + segment } +
        byteArrayOf(0xff.toByte(), 0xd9.toByte())

private fun jpegWithEntropy(
    headerSegments: Array<ByteArray>,
    entropy: ByteArray,
): ByteArray = byteArrayOf(0xff.toByte(), 0xd8.toByte()) +
    headerSegments.fold(ByteArray(0)) { all, segment -> all + segment } +
    segment(0xda, ByteArray(0)) +
    entropy +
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
