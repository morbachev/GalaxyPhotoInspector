package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataFormat
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerState
import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SamsungSefTrailerParserTest {
    @Test
    fun noSeftIsNotPresent() {
        val result = parse(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte()))

        assertEquals(SamsungSefTrailerState.NOT_PRESENT, result.state)
        assertFalse(result.seftPresent)
    }

    @Test
    fun malformedFooterFailsClosed() {
        val bytes = ByteArray(24).also {
            writeLe32(it, it.size - 8, 0xffff_ffffL)
            "SEFT".encodeToByteArray().copyInto(it, it.size - 4)
        }

        val result = parse(bytes)

        assertEquals(SamsungSefTrailerState.MALFORMED, result.state)
        assertTrue(result.issues.contains("DIRECTORY_SIZE_OUT_OF_RANGE"))
    }

    @Test
    fun truncatedDirectoryFailsClosed() {
        val bytes = ByteArray(20).also {
            writeLe32(it, 12, 32)
            "SEFT".encodeToByteArray().copyInto(it, 16)
        }

        assertEquals(SamsungSefTrailerState.MALFORMED, parse(bytes).state)
    }

    @Test
    fun zeroEntryDirectoryIsStructurallyValidButNotMotion() {
        val result = parse(sefFile())

        assertEquals(SamsungSefTrailerState.STRUCTURE_CONFIRMED, result.state)
        assertEquals(0, result.entryCount)
        assertFalse(result.motionData.present)
    }

    @Test
    fun unknownTagIsListedWithoutPayloadDump() {
        val result = parse(sefFile(Entry(0x1234, "Synthetic_Unknown", byteArrayOf(1, 2, 3))))

        assertEquals(SamsungSefTrailerState.STRUCTURE_CONFIRMED, result.state)
        assertEquals(0x1234, result.entries.single().tagId)
        assertNull(result.entries.single().recognizedName)
        assertEquals(3L, result.entries.single().payloadLength)
    }

    @Test
    fun knownLittleEndianEntriesAreRecognizedAndValuesStaySummarized() {
        val editor = "{\"representativeFrame\":7,\"motion_trim\":true}".encodeToByteArray()
        val result = parse(
            sefFile(
                Entry(0x0ba1, "PhotoEditor_Re_Edit_Data", editor),
                Entry(0x0a31, "MotionPhoto_Version", "mpv3".encodeToByteArray()),
            )
        )

        assertEquals(SamsungSefTrailerState.STRUCTURE_CONFIRMED, result.state)
        assertTrue(result.photoEditor.present)
        assertEquals(true, result.photoEditor.structuredPayload)
        assertTrue(result.photoEditor.motionRelatedKeys.contains("REPRESENTATIVE_FRAME_KEY_PRESENT"))
        assertTrue(result.photoEditor.motionRelatedKeys.contains("MOTION_TRIM_KEY_PRESENT"))
        assertEquals("MPV3", result.motionVersion.safeSummary)
    }

    @Test
    fun validMpv2ReferenceFindsBoundedVideoBoxes() {
        val video = syntheticVideo()
        val videoOffset = JPEG_PREFIX.size.toLong()
        val reference = "mpv2".encodeToByteArray() + be32(videoOffset) + be32(video.size.toLong())
        val result = parse(
            sefFile(
                Entry(0x0a30, "MotionPhoto_Data", reference),
                Entry(0x0a31, "MotionPhoto_Version", "mpv2".encodeToByteArray()),
                preRecordBytes = video,
            )
        )

        assertEquals(SamsungMotionDataFormat.MPV2_REFERENCE, result.motionData.format)
        assertTrue(result.motionData.video.boundsValid)
        assertTrue(result.motionData.video.ftypPresent)
        assertTrue(result.motionData.video.moovPresent)
        assertTrue(result.motionData.video.mdatPresent)
        assertEquals("ISOBMFF_VIDEO_TRACK_CONFIRMED", result.motionData.video.signature)
        assertTrue(result.motionData.video.videoTrackConfirmed)
    }

    @Test
    fun rawEmbeddedVideoIsRecognizedOnlyWithStructuralBoxes() {
        val bytes = sefFile(Entry(0x0a30, "MotionPhoto_Data", syntheticVideo()))
        val result = parse(bytes)

        assertEquals(SamsungMotionDataFormat.EMBEDDED_VIDEO, result.motionData.format)
        assertTrue(result.motionData.video.boundsValid)
        assertEquals(
            result.directoryOffset,
            result.motionData.payloadOffset!! + result.motionData.payloadLength!!,
        )
    }

    @Test
    fun strictSamsungDetectorPromotesValidVideoWithoutOptionalEntries() {
        val parsed = parse(sefFile(Entry(0x0a30, "MotionPhoto_Data", syntheticVideo())))

        val result = SamsungMotionPhotoDetector.detect("image/jpeg", completeJpeg(), parsed)

        assertEquals(MotionPhotoStatus.MOTION, result.status)
        assertEquals(MotionPhotoReason.SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED, result.reason)
        assertEquals(parsed.motionData.video.offset, result.estimatedStillBytes)
        assertEquals(parsed.motionData.video.length, result.estimatedMotionBytes)
        assertFalse(parsed.motionVersion.present)
        assertFalse(parsed.photoEditor.present)
    }

    @Test
    fun strictSamsungDetectorRejectsMissingOrNonVideoTrack() {
        val seftOnly = parse(sefFile())
        val noTrack = parse(
            sefFile(Entry(0x0a30, "MotionPhoto_Data", syntheticVideo(handler = null)))
        )
        val audioOnly = parse(
            sefFile(Entry(0x0a30, "MotionPhoto_Data", syntheticVideo(handler = "soun")))
        )

        assertEquals(
            MotionPhotoStatus.NOT_MOTION,
            SamsungMotionPhotoDetector.detect("image/jpeg", completeJpeg(), seftOnly).status,
        )
        listOf(noTrack, audioOnly).forEach { evidence ->
            assertEquals(
                MotionPhotoStatus.UNKNOWN,
                SamsungMotionPhotoDetector.detect("image/jpeg", completeJpeg(), evidence).status,
            )
        }
    }

    @Test
    fun truncatedMpv2AndUnknownPayloadRemainUnsupported() {
        val truncated = parse(
            sefFile(Entry(0x0a30, "MotionPhoto_Data", "mpv2".encodeToByteArray()))
        )
        val unknown = parse(
            sefFile(Entry(0x0a30, "MotionPhoto_Data", byteArrayOf(1, 2, 3, 4, 5)))
        )
        val unprovenMpv3Reference = parse(
            sefFile(
                Entry(
                    0x0a30,
                    "MotionPhoto_Data",
                    "mpv3".encodeToByteArray() + be32(4) + be32(16),
                )
            )
        )

        assertEquals(SamsungMotionDataFormat.UNKNOWN, truncated.motionData.format)
        assertEquals(SamsungMotionDataFormat.UNKNOWN, unknown.motionData.format)
        assertEquals(SamsungMotionDataFormat.UNKNOWN, unprovenMpv3Reference.motionData.format)
    }

    @Test
    fun invalidMpv2OffsetAndSizeFailBoundsClosed() {
        val beyond = "mpv2".encodeToByteArray() + be32(0xffff_ff00L) + be32(128)
        val zero = "mpv2".encodeToByteArray() + be32(4) + be32(0)

        listOf(beyond, zero).forEach { payload ->
            val result = parse(sefFile(Entry(0x0a30, "MotionPhoto_Data", payload)))
            assertFalse(result.motionData.video.boundsValid)
            assertEquals("VIDEO_BOUNDS_INVALID", result.motionData.video.issue)
        }
    }

    @Test
    fun mismatchedKnownNameAndEndianLookingTagAreMalformed() {
        val wrongName = parse(sefFile(Entry(0x0a30, "MotionPhoto_Version", byteArrayOf(1))))
        val endianLooking = parse(sefFile(Entry(0x300a, "MotionPhoto_Data", byteArrayOf(1))))

        assertEquals(SamsungSefTrailerState.MALFORMED, wrongName.state)
        assertEquals(SamsungSefTrailerState.STRUCTURE_CONFIRMED, endianLooking.state)
        assertNull(endianLooking.entries.single().recognizedName)
        assertFalse(endianLooking.motionData.present)
    }

    @Test
    fun duplicateTagFailsClosed() {
        val result = parse(
            sefFile(
                Entry(0x0a31, "MotionPhoto_Version", "mpv2".encodeToByteArray()),
                Entry(0x0a31, "MotionPhoto_Version", "mpv3".encodeToByteArray()),
            )
        )

        assertEquals(SamsungSefTrailerState.MALFORMED, result.state)
        assertTrue(result.issues.contains("DUPLICATE_ENTRY_TAG"))
    }

    @Test
    fun overlappingRecordRangesFailClosed() {
        val bytes = sefFile(
            Entry(0x0ba1, "PhotoEditor_Re_Edit_Data", byteArrayOf(1)),
            Entry(0x1234, "Synthetic", byteArrayOf(2)),
        )
        val directoryOffset = directoryOffset(bytes)
        val firstEntryOffset = directoryOffset + 12
        val secondEntryOffset = firstEntryOffset + 12
        bytes.copyOfRange(firstEntryOffset + 4, firstEntryOffset + 12)
            .copyInto(bytes, secondEntryOffset + 4)

        val result = parse(bytes)

        assertEquals(SamsungSefTrailerState.MALFORMED, result.state)
        assertTrue(result.issues.contains("OVERLAPPING_ENTRY_DATA"))
    }

    @Test
    fun excessiveEntryCountFailsBeforeEntryReads() {
        val bytes = sefFile()
        val directoryOffset = directoryOffset(bytes)
        writeLe32(bytes, directoryOffset + 8, 4_097)

        val result = parse(bytes)

        assertEquals(SamsungSefTrailerState.MALFORMED, result.state)
        assertTrue(result.issues.contains("ENTRY_COUNT_LIMIT_EXCEEDED"))
    }

    @Test
    fun unsignedNegativeEquivalentAndHugeRecordLengthFailBoundsClosed() {
        val offsetOverflow = sefFile(Entry(0x1234, "Synthetic", byteArrayOf(1)))
        val offsetEntry = directoryOffset(offsetOverflow) + 12
        writeLe32(offsetOverflow, offsetEntry + 4, 0xffff_ffffL)

        val hugeRecord = sefFile(Entry(0x1234, "Synthetic", byteArrayOf(1)))
        val sizeEntry = directoryOffset(hugeRecord) + 12
        writeLe32(hugeRecord, sizeEntry + 8, 0xffff_ffffL)

        listOf(offsetOverflow, hugeRecord).forEach { bytes ->
            val result = parse(bytes)
            assertEquals(SamsungSefTrailerState.MALFORMED, result.state)
            assertTrue(result.issues.contains("ENTRY_BOUNDS_INVALID"))
        }
    }

    @Test
    fun oversizedNameThatWouldPushPayloadOutsideRecordFailsClosed() {
        val bytes = sefFile(Entry(0x1234, "Synthetic", byteArrayOf(1)))
        val directoryOffset = directoryOffset(bytes)
        val negativeOffset = readLe32(bytes, directoryOffset + 12 + 4)
        val recordOffset = directoryOffset - negativeOffset.toInt()
        writeLe32(bytes, recordOffset + 4, 257)

        val result = parse(bytes)

        assertEquals(SamsungSefTrailerState.MALFORMED, result.state)
        assertTrue(result.issues.contains("ENTRY_NAME_LENGTH_INVALID"))
    }

    @Test
    fun cancellationStopsFurtherReads() {
        val bytes = sefFile(
            *(1..100).map { index ->
                Entry(0x2000 + index, "Synthetic_$index", byteArrayOf(index.toByte()))
            }.toTypedArray()
        )
        var checkpoints = 0
        val reader = CountingReader(bytes)

        try {
            SamsungSefTrailerParser.parse(reader, bytes.size.toLong(), JPEG_EOI_OFFSET) {
                checkpoints++
                if (checkpoints == 8) throw CancellationException("synthetic")
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            val readsAtCancellation = reader.readCount
            assertTrue(readsAtCancellation > 0)
            assertEquals(readsAtCancellation, reader.readCount)
        }
    }

    private fun parse(bytes: ByteArray) = SamsungSefTrailerParser.parse(
        reader = CountingReader(bytes),
        fileSize = bytes.size.toLong(),
        jpegEoiOffset = JPEG_EOI_OFFSET,
    )
}

private data class Entry(val tag: Int, val name: String, val payload: ByteArray)

private fun sefFile(vararg entries: Entry, preRecordBytes: ByteArray = byteArrayOf()): ByteArray {
    val records = entries.map { entry ->
        ByteArray(8).also { header ->
            writeLe16(header, 0, 0)
            writeLe16(header, 2, entry.tag)
            writeLe32(header, 4, entry.name.length.toLong())
        } + entry.name.encodeToByteArray() + entry.payload
    }
    val data = JPEG_PREFIX + preRecordBytes + records.fold(byteArrayOf()) { all, record -> all + record }
    val directory = ByteArray(12 + entries.size * 12)
    "SEFH".encodeToByteArray().copyInto(directory, 0)
    writeLe32(directory, 4, 106)
    writeLe32(directory, 8, entries.size.toLong())
    var recordOffset = JPEG_PREFIX.size + preRecordBytes.size
    entries.indices.forEach { index ->
        val directoryEntry = 12 + index * 12
        val record = records[index]
        writeLe16(directory, directoryEntry, 0)
        writeLe16(directory, directoryEntry + 2, entries[index].tag)
        writeLe32(directory, directoryEntry + 4, (data.size - recordOffset).toLong())
        writeLe32(directory, directoryEntry + 8, record.size.toLong())
        recordOffset += record.size
    }
    val footer = ByteArray(8)
    writeLe32(footer, 0, directory.size.toLong())
    "SEFT".encodeToByteArray().copyInto(footer, 4)
    return data + directory + footer
}

private fun syntheticVideo(handler: String? = "vide"): ByteArray {
    val mdiaPayload = handler?.let {
        box("hdlr", ByteArray(8) + it.encodeToByteArray())
    } ?: byteArrayOf()
    return box("ftyp", "mp42isom".encodeToByteArray()) +
        box("moov", box("trak", box("mdia", mdiaPayload))) +
        box("mdat")
}

private fun box(type: String, payload: ByteArray = byteArrayOf()): ByteArray =
    be32((8 + payload.size).toLong()) + type.encodeToByteArray() + payload

private fun directoryOffset(bytes: ByteArray): Int {
    val directorySize = readLe32(bytes, bytes.size - 8).toInt()
    return bytes.size - 8 - directorySize
}

private fun writeLe16(bytes: ByteArray, offset: Int, value: Int) {
    bytes[offset] = value.toByte()
    bytes[offset + 1] = (value ushr 8).toByte()
}

private fun writeLe32(bytes: ByteArray, offset: Int, value: Long) {
    repeat(4) { index -> bytes[offset + index] = (value ushr (index * 8)).toByte() }
}

private fun readLe32(bytes: ByteArray, offset: Int): Long =
    (0..3).fold(0L) { value, index ->
        value or ((bytes[offset + index].toLong() and 0xffL) shl (index * 8))
    }

private fun be32(value: Long): ByteArray = ByteArray(4) { index ->
    (value ushr ((3 - index) * 8)).toByte()
}

private class CountingReader(private val bytes: ByteArray) : DiagnosticRandomAccessReader {
    var readCount = 0
        private set

    override fun readAt(offset: Long, byteCount: Int): ByteArray? {
        readCount++
        if (offset < 0 || offset > bytes.size || byteCount < 0) return null
        val end = minOf(bytes.size.toLong(), offset + byteCount).toInt()
        return bytes.copyOfRange(offset.toInt(), end)
    }
}

private val JPEG_PREFIX = byteArrayOf(
    0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte(),
)
private const val JPEG_EOI_OFFSET = 2L

private fun completeJpeg() = JpegStructureEvidence(
    isJpeg = true,
    scanComplete = true,
    eoiOffset = JPEG_EOI_OFFSET,
    bytesAfterEoi = 0L,
)
