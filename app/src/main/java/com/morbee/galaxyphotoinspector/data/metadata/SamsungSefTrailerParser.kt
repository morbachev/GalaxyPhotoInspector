package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionDataFormat
import com.morbee.galaxyphotoinspector.domain.model.SamsungMotionVersionEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungPhotoEditorEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefEntryEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerEvidence
import com.morbee.galaxyphotoinspector.domain.model.SamsungSefTrailerState
import com.morbee.galaxyphotoinspector.domain.model.SamsungVideoEvidence
import java.util.Locale

/**
 * Strict, bounded diagnostic parser for the reverse-engineered Samsung SEF trailer layout.
 * A successful parse is evidence only and is never a production Motion Photo classification.
 */
internal object SamsungSefTrailerParser {
    fun parse(
        reader: DiagnosticRandomAccessReader,
        fileSize: Long?,
        jpegEoiOffset: Long?,
        checkpoint: () -> Unit = {},
    ): SamsungSefTrailerEvidence {
        checkpoint()
        val size = fileSize?.takeIf { it >= FOOTER_BYTES }
            ?: return SamsungSefTrailerEvidence()
        val footerOffset = size - FOOTER_BYTES
        val footer = reader.readExact(footerOffset, FOOTER_BYTES)
            ?: return SamsungSefTrailerEvidence(
                state = SamsungSefTrailerState.READ_ERROR,
                footerOffset = footerOffset,
                issues = listOf("FOOTER_READ_FAILED"),
            )
        if (!footer.matchesAt(4, SEFT)) return SamsungSefTrailerEvidence()

        val directoryBytes = footer.readUInt32Le(0)
        val totalTrailerBytes = checkedAdd(directoryBytes, FOOTER_BYTES.toLong())
            ?: return malformed(footerOffset, "TRAILER_SIZE_OVERFLOW")
        if (directoryBytes < DIRECTORY_HEADER_BYTES || directoryBytes > MAX_DIRECTORY_BYTES) {
            return malformed(footerOffset, "DIRECTORY_SIZE_OUT_OF_RANGE")
        }
        val directoryOffset = checkedSubtract(size, totalTrailerBytes)
            ?: return malformed(footerOffset, "DIRECTORY_OFFSET_OUT_OF_RANGE")
        val header = reader.readExact(directoryOffset, DIRECTORY_HEADER_BYTES)
            ?: return malformed(footerOffset, "DIRECTORY_HEADER_READ_FAILED", directoryOffset)
        if (!header.matchesAt(0, SEFH)) {
            return malformed(footerOffset, "SEFH_NOT_FOUND", directoryOffset)
        }
        val directoryVersion = header.readUInt32Le(4)
        val entryCountLong = header.readUInt32Le(8)
        if (entryCountLong > MAX_ENTRY_COUNT) {
            return malformed(
                footerOffset,
                "ENTRY_COUNT_LIMIT_EXCEEDED",
                directoryOffset,
                sefhPresent = true,
                version = directoryVersion,
            )
        }
        val expectedDirectoryBytes = checkedAdd(
            DIRECTORY_HEADER_BYTES.toLong(),
            checkedMultiply(entryCountLong, DIRECTORY_ENTRY_BYTES.toLong())
                ?: return malformed(footerOffset, "DIRECTORY_SIZE_OVERFLOW", directoryOffset),
        ) ?: return malformed(footerOffset, "DIRECTORY_SIZE_OVERFLOW", directoryOffset)
        if (expectedDirectoryBytes != directoryBytes) {
            return malformed(
                footerOffset,
                "DIRECTORY_SIZE_MISMATCH",
                directoryOffset,
                sefhPresent = true,
                version = directoryVersion,
                entryCount = entryCountLong.toSafeInt(),
            )
        }

        val entryCount = entryCountLong.toInt()
        val entries = ArrayList<ParsedSefEntry>(minOf(entryCount, MAX_RECORDED_ENTRIES))
        val seenTags = HashSet<Int>()
        val ranges = ArrayList<LongRange>()
        val firstEntryOffset = checkedAdd(directoryOffset, DIRECTORY_HEADER_BYTES.toLong())
            ?: return malformed(footerOffset, "ENTRY_OFFSET_OVERFLOW", directoryOffset)
        for (index in 0 until entryCount) {
            checkpoint()
            val entryOffset = checkedAdd(
                firstEntryOffset,
                index.toLong() * DIRECTORY_ENTRY_BYTES,
            ) ?: return malformed(footerOffset, "ENTRY_OFFSET_OVERFLOW", directoryOffset)
            val entry = reader.readExact(entryOffset, DIRECTORY_ENTRY_BYTES)
                ?: return malformed(footerOffset, "TRUNCATED_DIRECTORY_ENTRY", directoryOffset)
            val flags = entry.readUInt16Le(0)
            val tag = entry.readUInt16Le(2)
            val negativeOffset = entry.readUInt32Le(4)
            val recordSize = entry.readUInt32Le(8)
            if (recordSize < RECORD_HEADER_BYTES ||
                negativeOffset < recordSize ||
                negativeOffset > directoryOffset
            ) {
                return malformed(footerOffset, "ENTRY_BOUNDS_INVALID", directoryOffset)
            }
            val recordOffset = directoryOffset - negativeOffset
            val recordEnd = checkedAdd(recordOffset, recordSize)
                ?: return malformed(footerOffset, "ENTRY_RANGE_OVERFLOW", directoryOffset)
            if (recordOffset < 0L || recordEnd > directoryOffset) {
                return malformed(footerOffset, "ENTRY_OUTSIDE_DATA_REGION", directoryOffset)
            }
            val range = recordOffset until recordEnd
            if (ranges.any { it.overlaps(range) }) {
                return malformed(footerOffset, "OVERLAPPING_ENTRY_DATA", directoryOffset)
            }
            if (!seenTags.add(tag)) {
                return malformed(footerOffset, "DUPLICATE_ENTRY_TAG", directoryOffset)
            }
            val recordHeader = reader.readExact(recordOffset, RECORD_HEADER_BYTES)
                ?: return malformed(footerOffset, "ENTRY_HEADER_READ_FAILED", directoryOffset)
            if (recordHeader.readUInt16Le(0) != flags || recordHeader.readUInt16Le(2) != tag) {
                return malformed(footerOffset, "ENTRY_HEADER_MISMATCH", directoryOffset)
            }
            val nameLength = recordHeader.readUInt32Le(4)
            if (nameLength > MAX_ENTRY_NAME_BYTES ||
                checkedAdd(RECORD_HEADER_BYTES.toLong(), nameLength) == null ||
                RECORD_HEADER_BYTES.toLong() + nameLength > recordSize
            ) {
                return malformed(footerOffset, "ENTRY_NAME_LENGTH_INVALID", directoryOffset)
            }
            val nameBytes = reader.readExact(recordOffset + RECORD_HEADER_BYTES, nameLength.toInt())
                ?: return malformed(footerOffset, "ENTRY_NAME_READ_FAILED", directoryOffset)
            if (!nameBytes.isSafeEntryName()) {
                return malformed(footerOffset, "ENTRY_NAME_INVALID", directoryOffset)
            }
            val name = nameBytes.toString(Charsets.US_ASCII)
            val knownName = KNOWN_TAG_NAMES[tag]
            if (knownName != null && name != knownName) {
                return malformed(footerOffset, "KNOWN_TAG_NAME_MISMATCH", directoryOffset)
            }
            val payloadOffset = recordOffset + RECORD_HEADER_BYTES + nameLength
            val payloadLength = recordSize - RECORD_HEADER_BYTES - nameLength
            ranges += range
            entries += ParsedSefEntry(tag, name, payloadOffset, payloadLength)
        }

        checkpoint()
        val photoEditor = entries.firstOrNull { it.tag == TAG_PHOTO_EDITOR }
            ?.let { inspectPhotoEditor(reader, it, checkpoint) }
            ?: SamsungPhotoEditorEvidence()
        val motionVersion = entries.firstOrNull { it.tag == TAG_MOTION_VERSION }
            ?.let { inspectMotionVersion(reader, it, checkpoint) }
            ?: SamsungMotionVersionEvidence()
        val motionData = entries.firstOrNull { it.tag == TAG_MOTION_DATA }
            ?.let {
                inspectMotionData(
                    reader = reader,
                    entry = it,
                    fileSize = size,
                    jpegEoiOffset = jpegEoiOffset,
                    directoryOffset = directoryOffset,
                    checkpoint = checkpoint,
                )
            }
            ?: SamsungMotionDataEvidence()

        return SamsungSefTrailerEvidence(
            state = SamsungSefTrailerState.STRUCTURE_CONFIRMED,
            seftPresent = true,
            sefhPresent = true,
            footerOffset = footerOffset,
            directoryOffset = directoryOffset,
            directoryVersion = directoryVersion,
            entryCount = entryCount,
            entries = entries.take(MAX_RECORDED_ENTRIES).map { parsed ->
                SamsungSefEntryEvidence(
                    tagId = parsed.tag,
                    recognizedName = KNOWN_TAG_NAMES[parsed.tag],
                    payloadOffset = parsed.payloadOffset,
                    payloadLength = parsed.payloadLength,
                )
            },
            photoEditor = photoEditor,
            motionData = motionData,
            motionVersion = motionVersion,
            issues = buildList {
                if (entries.size > MAX_RECORDED_ENTRIES) add("ENTRY_OUTPUT_TRUNCATED")
                motionData.video.issue?.let(::add)
            }.distinct(),
        )
    }

    private fun inspectPhotoEditor(
        reader: DiagnosticRandomAccessReader,
        entry: ParsedSefEntry,
        checkpoint: () -> Unit,
    ): SamsungPhotoEditorEvidence {
        checkpoint()
        val bytes = reader.readExact(
            entry.payloadOffset,
            minOf(entry.payloadLength, MAX_PHOTO_EDITOR_INSPECTION_BYTES).toInt(),
        )
        val structured = bytes?.let { payload ->
            var first: Byte? = null
            for (index in payload.indices) {
                if (index % PAYLOAD_CHECKPOINT_BYTES == 0) checkpoint()
                val byte = payload[index]
                if (byte != 0.toByte() && !byte.toInt().toChar().isWhitespace()) {
                    first = byte
                    break
                }
            }
            first == '{'.code.toByte() || first == '['.code.toByte()
        }
        val text = bytes?.toString(Charsets.ISO_8859_1)?.lowercase(Locale.ROOT).orEmpty()
        val keys = buildList {
            checkpoint()
            if (REPRESENTATIVE_FRAME_KEYS.any(text::contains)) add("REPRESENTATIVE_FRAME_KEY_PRESENT")
            if (MOTION_START_KEYS.any(text::contains)) add("MOTION_START_KEY_PRESENT")
            if (MOTION_END_KEYS.any(text::contains)) add("MOTION_END_KEY_PRESENT")
            if (MOTION_MUTE_KEYS.any(text::contains)) add("MOTION_MUTE_KEY_PRESENT")
            if (MOTION_TRIM_KEYS.any(text::contains)) add("MOTION_TRIM_KEY_PRESENT")
        }
        return SamsungPhotoEditorEvidence(
            present = true,
            payloadOffset = entry.payloadOffset,
            payloadLength = entry.payloadLength,
            structuredPayload = structured,
            motionRelatedKeys = keys,
        )
    }

    private fun inspectMotionVersion(
        reader: DiagnosticRandomAccessReader,
        entry: ParsedSefEntry,
        checkpoint: () -> Unit,
    ): SamsungMotionVersionEvidence {
        checkpoint()
        val bytes = reader.readExact(
            entry.payloadOffset,
            minOf(entry.payloadLength, MAX_VERSION_INSPECTION_BYTES).toInt(),
        )
        val summary = when {
            bytes == null -> "READ_FAILED"
            bytes.size >= 4 && bytes.copyOfRange(0, 4).contentEquals(MPV2) -> "MPV2"
            bytes.size >= 4 && bytes.copyOfRange(0, 4).contentEquals(MPV3) -> "MPV3"
            bytes.isNotEmpty() && bytes.all { (it.toInt() and 0xff) in SAFE_VERSION_ASCII } ->
                "PRINTABLE_ASCII_${bytes.size}_BYTES"
            else -> "BINARY_${bytes.size}_BYTES"
        }
        return SamsungMotionVersionEvidence(
            present = true,
            payloadOffset = entry.payloadOffset,
            payloadLength = entry.payloadLength,
            safeSummary = summary,
        )
    }

    private fun inspectMotionData(
        reader: DiagnosticRandomAccessReader,
        entry: ParsedSefEntry,
        fileSize: Long,
        jpegEoiOffset: Long?,
        directoryOffset: Long,
        checkpoint: () -> Unit,
    ): SamsungMotionDataEvidence {
        checkpoint()
        val prefixBytes = reader.readExact(
            entry.payloadOffset,
            minOf(entry.payloadLength, MAX_MOTION_PREFIX_BYTES).toInt(),
        )
        val safePrefix = prefixBytes?.take(4)?.toByteArray()?.safeSignatureSummary()
        if (entry.payloadLength == MPV_REFERENCE_BYTES.toLong() && prefixBytes?.size == MPV_REFERENCE_BYTES &&
            (prefixBytes.matchesAt(0, MPV2) || prefixBytes.matchesAt(0, MPV3))
        ) {
            val videoOffset = prefixBytes.readUInt32Be(4)
            val videoLength = prefixBytes.readUInt32Be(8)
            val video = inspectVideoRegion(
                reader,
                videoOffset,
                videoLength,
                fileSize,
                jpegEoiOffset,
                directoryOffset,
                checkpoint,
            )
            return SamsungMotionDataEvidence(
                present = true,
                payloadOffset = entry.payloadOffset,
                payloadLength = entry.payloadLength,
                prefix = safePrefix,
                format = if (prefixBytes.matchesAt(0, MPV2)) {
                    SamsungMotionDataFormat.MPV2_REFERENCE
                } else {
                    SamsungMotionDataFormat.MPV3_REFERENCE
                },
                video = video,
            )
        }

        val embeddedVideo = inspectVideoRegion(
            reader,
            entry.payloadOffset,
            entry.payloadLength,
            fileSize,
            jpegEoiOffset,
            directoryOffset,
            checkpoint,
        )
        return SamsungMotionDataEvidence(
            present = true,
            payloadOffset = entry.payloadOffset,
            payloadLength = entry.payloadLength,
            prefix = safePrefix,
            format = if (embeddedVideo.boundsValid && embeddedVideo.ftypPresent) {
                SamsungMotionDataFormat.EMBEDDED_VIDEO
            } else {
                SamsungMotionDataFormat.UNKNOWN
            },
            video = embeddedVideo,
        )
    }

    private fun inspectVideoRegion(
        reader: DiagnosticRandomAccessReader,
        offset: Long,
        length: Long,
        fileSize: Long,
        jpegEoiOffset: Long?,
        directoryOffset: Long,
        checkpoint: () -> Unit,
    ): SamsungVideoEvidence {
        val end = checkedAdd(offset, length)
        val afterJpeg = jpegEoiOffset?.let { eoi ->
            checkedAdd(eoi, 2L)?.let { jpegEnd -> offset >= jpegEnd } ?: false
        } ?: true
        if (offset < 0L || length <= 0L || end == null || end > fileSize || end > directoryOffset ||
            !afterJpeg
        ) {
            return SamsungVideoEvidence(
                offset = offset,
                length = length,
                boundsValid = false,
                issue = "VIDEO_BOUNDS_INVALID",
            )
        }
        var cursor = offset
        var boxCount = 0
        var ftyp = false
        var moov = false
        var mdat = false
        var malformed = false
        while (cursor < end && boxCount < MAX_VIDEO_BOXES) {
            checkpoint()
            val header = reader.readExact(
                cursor,
                minOf(ISOBMFF_LARGE_HEADER_BYTES.toLong(), end - cursor).toInt(),
            )
                ?: run {
                    malformed = true
                    break
                }
            if (header.size < ISOBMFF_HEADER_BYTES) {
                malformed = true
                break
            }
            val size32 = header.readUInt32Be(0)
            val typeBytes = header.copyOfRange(4, 8)
            if (!typeBytes.all { (it.toInt() and 0xff) in BOX_TYPE_ASCII }) {
                malformed = true
                break
            }
            val headerBytes: Long
            val boxSize: Long
            when (size32) {
                0L -> {
                    headerBytes = ISOBMFF_HEADER_BYTES.toLong()
                    boxSize = end - cursor
                }
                1L -> {
                    if (header.size < ISOBMFF_LARGE_HEADER_BYTES) {
                        malformed = true
                        break
                    }
                    headerBytes = ISOBMFF_LARGE_HEADER_BYTES.toLong()
                    boxSize = header.readUInt64BeOrNegative(8)
                }
                else -> {
                    headerBytes = ISOBMFF_HEADER_BYTES.toLong()
                    boxSize = size32
                }
            }
            val boxEnd = checkedAdd(cursor, boxSize)
            if (boxSize < headerBytes || boxEnd == null || boxEnd > end) {
                malformed = true
                break
            }
            when (typeBytes.toString(Charsets.US_ASCII)) {
                "ftyp" -> {
                    val brand = if (boxSize >= headerBytes + FTYP_MIN_PAYLOAD_BYTES) {
                        reader.readExact(cursor + headerBytes, FTYP_BRAND_BYTES)
                    } else {
                        null
                    }
                    if (brand == null ||
                        !brand.all { (it.toInt() and 0xff) in BOX_TYPE_ASCII }
                    ) {
                        malformed = true
                        break
                    }
                    ftyp = true
                }
                "moov" -> moov = true
                "mdat" -> mdat = true
            }
            boxCount++
            cursor = boxEnd
        }
        if (boxCount >= MAX_VIDEO_BOXES && cursor < end) malformed = true
        val structureConfirmed = !malformed && cursor == end && ftyp && moov && mdat
        return SamsungVideoEvidence(
            offset = offset,
            length = length,
            boundsValid = true,
            signature = when {
                structureConfirmed -> "ISOBMFF_FTYP_MOOV_MDAT"
                ftyp -> "ISOBMFF_FTYP_PARTIAL"
                else -> null
            },
            ftypPresent = ftyp,
            moovPresent = moov,
            mdatPresent = mdat,
            issue = when {
                malformed -> "VIDEO_BOX_STRUCTURE_MALFORMED"
                !structureConfirmed -> "VIDEO_STRUCTURE_UNCONFIRMED"
                else -> null
            },
        )
    }

    private fun malformed(
        footerOffset: Long,
        issue: String,
        directoryOffset: Long? = null,
        sefhPresent: Boolean = false,
        version: Long? = null,
        entryCount: Int? = null,
    ) = SamsungSefTrailerEvidence(
        state = SamsungSefTrailerState.MALFORMED,
        seftPresent = true,
        sefhPresent = sefhPresent,
        footerOffset = footerOffset,
        directoryOffset = directoryOffset,
        directoryVersion = version,
        entryCount = entryCount,
        issues = listOf(issue),
    )
}

private data class ParsedSefEntry(
    val tag: Int,
    val name: String,
    val payloadOffset: Long,
    val payloadLength: Long,
)

private fun DiagnosticRandomAccessReader.readExact(offset: Long, count: Int): ByteArray? {
    if (offset < 0L || count < 0) return null
    return readAt(offset, count)?.takeIf { it.size == count }
}

private fun LongRange.overlaps(other: LongRange): Boolean =
    first <= other.last && other.first <= last

private fun checkedAdd(left: Long, right: Long): Long? =
    if (left < 0L || right < 0L || left > Long.MAX_VALUE - right) null else left + right

private fun checkedSubtract(left: Long, right: Long): Long? =
    if (left < 0L || right < 0L || right > left) null else left - right

private fun checkedMultiply(left: Long, right: Long): Long? =
    if (left < 0L || right < 0L || (left != 0L && right > Long.MAX_VALUE / left)) null
    else left * right

private fun Long.toSafeInt(): Int? = takeIf { it in 0..Int.MAX_VALUE }?.toInt()

private fun ByteArray.readUInt16Le(offset: Int): Int =
    (this[offset].toInt() and 0xff) or ((this[offset + 1].toInt() and 0xff) shl 8)

private fun ByteArray.readUInt32Le(offset: Int): Long =
    (this[offset].toLong() and 0xffL) or
        ((this[offset + 1].toLong() and 0xffL) shl 8) or
        ((this[offset + 2].toLong() and 0xffL) shl 16) or
        ((this[offset + 3].toLong() and 0xffL) shl 24)

private fun ByteArray.readUInt32Be(offset: Int): Long =
    ((this[offset].toLong() and 0xffL) shl 24) or
        ((this[offset + 1].toLong() and 0xffL) shl 16) or
        ((this[offset + 2].toLong() and 0xffL) shl 8) or
        (this[offset + 3].toLong() and 0xffL)

private fun ByteArray.readUInt64BeOrNegative(offset: Int): Long {
    if ((this[offset].toInt() and 0x80) != 0) return -1L
    var result = 0L
    repeat(8) { index -> result = (result shl 8) or (this[offset + index].toLong() and 0xffL) }
    return result
}

private fun ByteArray.matchesAt(offset: Int, expected: ByteArray): Boolean =
    offset >= 0 && size - offset >= expected.size &&
        expected.indices.all { index -> this[offset + index] == expected[index] }

private fun ByteArray.isSafeEntryName(): Boolean =
    isNotEmpty() && size <= MAX_ENTRY_NAME_BYTES && all { byte ->
        (byte.toInt() and 0xff) in SAFE_ENTRY_NAME_ASCII
    }

private fun ByteArray.safeSignatureSummary(): String = when {
    contentEquals(MPV2) -> "mpv2"
    contentEquals(MPV3) -> "mpv3"
    all { (it.toInt() and 0xff) in BOX_TYPE_ASCII } -> toString(Charsets.US_ASCII)
    else -> joinToString(" ") { "%02X".format(Locale.ROOT, it.toInt() and 0xff) }
}

private val SEFT = "SEFT".encodeToByteArray()
private val SEFH = "SEFH".encodeToByteArray()
private val MPV2 = "mpv2".encodeToByteArray()
private val MPV3 = "mpv3".encodeToByteArray()
private const val TAG_PHOTO_EDITOR = 0x0ba1
private const val TAG_MOTION_DATA = 0x0a30
private const val TAG_MOTION_VERSION = 0x0a31
private val KNOWN_TAG_NAMES = mapOf(
    TAG_PHOTO_EDITOR to "PhotoEditor_Re_Edit_Data",
    TAG_MOTION_DATA to "MotionPhoto_Data",
    TAG_MOTION_VERSION to "MotionPhoto_Version",
)
private const val FOOTER_BYTES = 8
private const val DIRECTORY_HEADER_BYTES = 12
private const val DIRECTORY_ENTRY_BYTES = 12
private const val RECORD_HEADER_BYTES = 8
private const val MPV_REFERENCE_BYTES = 12
private const val ISOBMFF_HEADER_BYTES = 8
private const val ISOBMFF_LARGE_HEADER_BYTES = 16
private const val FTYP_BRAND_BYTES = 4
private const val FTYP_MIN_PAYLOAD_BYTES = 8L
private const val MAX_DIRECTORY_BYTES = 1024L * 1024L
private const val MAX_ENTRY_COUNT = 4_096L
private const val MAX_RECORDED_ENTRIES = 128
private const val MAX_ENTRY_NAME_BYTES = 256L
private const val MAX_PHOTO_EDITOR_INSPECTION_BYTES = 64L * 1024L
private const val MAX_VERSION_INSPECTION_BYTES = 64L
private const val MAX_MOTION_PREFIX_BYTES = 16L
private const val MAX_VIDEO_BOXES = 512
private const val PAYLOAD_CHECKPOINT_BYTES = 4_096
private val SAFE_ENTRY_NAME_ASCII = 0x20..0x7e
private val SAFE_VERSION_ASCII = 0x20..0x7e
private val BOX_TYPE_ASCII = 0x20..0x7e
private val REPRESENTATIVE_FRAME_KEYS = listOf("representative", "coverframe", "bestframe")
private val MOTION_START_KEYS = listOf("motion_start", "motionstart", "starttimestamp")
private val MOTION_END_KEYS = listOf("motion_end", "motionend", "endtimestamp")
private val MOTION_MUTE_KEYS = listOf("motion_mute", "motionmute", "muted")
private val MOTION_TRIM_KEYS = listOf("motion_trim", "motiontrim", "trimstart", "trimend")
