package com.morbee.galaxyphotoinspector.data.metadata

import com.morbee.galaxyphotoinspector.domain.model.JpegSegmentEvidence
import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.PostEoiEvidence
import java.util.Locale

internal fun interface DiagnosticRandomAccessReader {
    fun readAt(offset: Long, byteCount: Int): ByteArray?
}

internal data class JpegStructureScan(
    val evidence: JpegStructureEvidence,
    val firstStandardXmp: ByteArray? = null,
)

internal data class JpegXmpInspection(
    val standardXmp: ByteArray? = null,
    val standardXmpCount: Int = 0,
    val extendedXmpMarkerFound: Boolean = false,
)

internal data class TailScanResult(
    val scannedBytes: Long,
    val ftypOffset: Long?,
    val candidateLimitReached: Boolean = false,
)

/** Bounded, pure scanners. Callers supply random-access reads and cancellation checkpoints. */
internal object MotionPhotoDiagnosticScanner {
    /**
     * Cheap production path for ordinary JPEGs. A terminal EOI proves there is no appended
     * Motion payload; non-terminal files are delegated to the full bounded marker scanner.
     */
    fun inspectTerminalJpegEnvelope(
        reader: DiagnosticRandomAccessReader,
        fileSize: Long?,
        checkpoint: () -> Unit = {},
    ): JpegStructureEvidence {
        checkpoint()
        val size = fileSize?.takeIf { it >= MIN_TERMINAL_JPEG_BYTES }
            ?: return JpegStructureEvidence(issue = "EMPTY_OR_UNKNOWN_SIZE")
        val start = reader.readAt(0L, 3)
            ?: return JpegStructureEvidence(issue = "JPEG_START_READ_FAILED")
        val isJpeg = start.size == 3 && start[0] == 0xff.toByte() &&
            start[1] == JPEG_START_OF_IMAGE.toByte() && start[2] == 0xff.toByte()
        if (!isJpeg) {
            return JpegStructureEvidence(
                bytesScanned = start.size.toLong(),
                issue = "JPEG_SOI_NOT_FOUND",
            )
        }
        checkpoint()
        val end = reader.readAt(size - 2L, 2)
            ?: return JpegStructureEvidence(
                isJpeg = true,
                bytesScanned = start.size.toLong(),
                issue = "JPEG_END_READ_FAILED",
            )
        val terminalEoi = end.size == 2 && end[0] == 0xff.toByte() &&
            end[1] == JPEG_END_OF_IMAGE.toByte()
        return JpegStructureEvidence(
            isJpeg = true,
            scanComplete = terminalEoi,
            bytesScanned = (start.size + end.size).toLong(),
            segmentCount = if (terminalEoi) 2 else 1,
            eoiOffset = if (terminalEoi) size - 2L else null,
            bytesAfterEoi = if (terminalEoi) 0L else null,
            issue = if (terminalEoi) null else "FULL_JPEG_SCAN_REQUIRED",
        )
    }

    fun inspectJpegStructure(
        reader: DiagnosticRandomAccessReader,
        fileSize: Long?,
        checkpoint: () -> Unit = {},
    ): JpegStructureScan {
        checkpoint()
        val size = fileSize?.takeIf { it > 0L }
            ?: return JpegStructureScan(JpegStructureEvidence(issue = "EMPTY_OR_UNKNOWN_SIZE"))
        val scanLimit = minOf(size, MAX_JPEG_FILE_SCAN_BYTES)
        val input = BufferedDiagnosticReader(reader, scanLimit, checkpoint)
        if (input.byteAt(0L) != 0xff || input.byteAt(1L) != JPEG_START_OF_IMAGE) {
            return JpegStructureScan(
                JpegStructureEvidence(
                    bytesScanned = minOf(size, 2L),
                    issue = "JPEG_SOI_NOT_FOUND",
                )
            )
        }

        val recorded = ArrayList<JpegSegmentEvidence>()
        var segmentCount = 0
        var omittedSegments = 0
        var offset = 2L
        var inEntropyData = false
        var eoiOffset: Long? = null
        var firstStandardXmp: ByteArray? = null
        var standardXmpCount = 0
        var extendedXmp = false
        var exifApp1 = false
        var exifTiff = false
        var inspectedAppBytes = 0L
        var issue: String? = null

        recordSegment(
            recorded = recorded,
            evidence = JpegSegmentEvidence("SOI", "0xFFD8", 0L, 2L),
            onRecorded = {},
            onOmitted = { omittedSegments++ },
        )
        segmentCount++

        markerLoop@ while (offset < scanLimit && segmentCount < MAX_JPEG_SEGMENTS) {
            checkpoint()
            val markerOffset: Long
            val marker: Int
            if (inEntropyData) {
                val entropyMarker = findMarkerInEntropy(input, offset, scanLimit, checkpoint)
                    ?: run {
                        issue = if (scanLimit < size) "JPEG_SCAN_LIMIT_REACHED" else "EOI_NOT_FOUND"
                        break@markerLoop
                    }
                markerOffset = entropyMarker.offset
                marker = entropyMarker.code
                offset = entropyMarker.offset + entropyMarker.consumedBytes
                inEntropyData = false
            } else {
                val parsed = findNextMarker(input, offset, scanLimit, checkpoint) ?: run {
                    issue = if (scanLimit < size) "JPEG_SCAN_LIMIT_REACHED" else "MARKER_NOT_FOUND"
                    break@markerLoop
                }
                markerOffset = parsed.offset
                marker = parsed.code
                offset = parsed.offset + parsed.consumedBytes
            }

            if (marker == JPEG_STUFFED_ZERO) {
                issue = "UNEXPECTED_STUFFED_MARKER_OUTSIDE_ENTROPY"
                continue
            }
            if (marker == JPEG_END_OF_IMAGE) {
                recordSegment(
                    recorded,
                    JpegSegmentEvidence("EOI", "0xFFD9", markerOffset, 2L),
                    {},
                    { omittedSegments++ },
                )
                segmentCount++
                eoiOffset = markerOffset
                break
            }
            if (marker == JPEG_START_OF_IMAGE || marker == JPEG_TEMP || marker in JPEG_RESTART_MARKERS) {
                recordSegment(
                    recorded,
                    JpegSegmentEvidence(markerName(marker), markerCode(marker), markerOffset, 2L),
                    {},
                    { omittedSegments++ },
                )
                segmentCount++
                continue
            }

            val lengthBytes = input.bytesAt(offset, 2) ?: run {
                issue = "TRUNCATED_SEGMENT_LENGTH"
                break
            }
            val declaredLength = lengthBytes.readUInt16(0)
            if (declaredLength < 2) {
                issue = "INVALID_SEGMENT_LENGTH"
                break
            }
            val payloadOffset = offset + 2L
            val payloadLength = declaredLength - 2
            val segmentEnd = payloadOffset + payloadLength
            if (segmentEnd > size || segmentEnd > scanLimit) {
                issue = "TRUNCATED_SEGMENT_PAYLOAD"
                break
            }

            val inspectableApp = marker in JPEG_APP_MARKERS || marker == JPEG_COMMENT
            val remainingInspectionBudget =
                (MAX_APP_SIGNATURE_BYTES_TOTAL - inspectedAppBytes).coerceAtLeast(0L)
            val inspectLength = if (inspectableApp) {
                minOf(
                    payloadLength.toLong(),
                    MAX_APP_SIGNATURE_BYTES_PER_SEGMENT.toLong(),
                    remainingInspectionBudget,
                ).toInt()
            } else {
                0
            }
            val inspectedPayload = if (inspectLength > 0) {
                checkpoint()
                input.bytesAt(payloadOffset, inspectLength)?.also {
                    inspectedAppBytes += it.size
                } ?: ByteArray(0)
            } else {
                ByteArray(0)
            }
            val classifications = classifyPayload(inspectedPayload)
            val prefix = inspectedPayload.take(MAX_SEGMENT_PREFIX_BYTES).toByteArray()

            if (marker == JPEG_APP1 && "EXIF_TIFF" in classifications) {
                exifApp1 = true
                exifTiff = hasExifTiffHeader(inspectedPayload)
            }
            if (marker == JPEG_APP1 && inspectedPayload.startsWith(JPEG_XMP_STANDARD_HEADER)) {
                standardXmpCount++
                val xmpLength = payloadLength - JPEG_XMP_STANDARD_HEADER.size
                if (firstStandardXmp == null && xmpLength in 1..MAX_DIAGNOSTIC_XMP_BYTES) {
                    checkpoint()
                    firstStandardXmp = input.bytesAt(
                        payloadOffset + JPEG_XMP_STANDARD_HEADER.size,
                        xmpLength,
                    )?.takeIf { it.size == xmpLength }
                }
            }
            if (marker == JPEG_APP1 && inspectedPayload.startsWith(JPEG_XMP_EXTENDED_HEADER)) {
                extendedXmp = true
            }

            recordSegment(
                recorded,
                JpegSegmentEvidence(
                    markerName = markerName(marker),
                    markerCode = markerCode(marker),
                    offset = markerOffset,
                    totalLengthBytes = declaredLength.toLong() + 2L,
                    payloadLengthBytes = payloadLength,
                    classifications = classifications,
                    prefixHex = prefix.toHexSummary(),
                    prefixAscii = prefix.toAsciiSummary(),
                ),
                {},
                { omittedSegments++ },
            )
            segmentCount++
            offset = segmentEnd
            if (marker == JPEG_START_OF_SCAN) inEntropyData = true
        }

        if (segmentCount >= MAX_JPEG_SEGMENTS && eoiOffset == null) {
            issue = "SEGMENT_LIMIT_REACHED"
        }
        val bytesAfterEoi = eoiOffset?.let { markerOffset ->
            (size - (markerOffset + 2L)).coerceAtLeast(0L)
        }
        val postEoi = if (eoiOffset != null && bytesAfterEoi != null && bytesAfterEoi > 0L) {
            inspectPostEoi(
                reader = reader,
                startOffset = eoiOffset + 2L,
                lengthBytes = bytesAfterEoi,
                checkpoint = checkpoint,
            )
        } else {
            null
        }
        return JpegStructureScan(
            evidence = JpegStructureEvidence(
                isJpeg = true,
                scanComplete = eoiOffset != null,
                bytesScanned = minOf(size, input.highestReadOffset),
                segmentCount = segmentCount,
                omittedSegmentCount = omittedSegments,
                segments = recorded.toList(),
                eoiOffset = eoiOffset,
                bytesAfterEoi = bytesAfterEoi,
                exifApp1Present = exifApp1,
                exifTiffHeaderPresent = exifTiff,
                standardXmpApp1Count = standardXmpCount,
                extendedXmpApp1Present = extendedXmp,
                postEoi = postEoi,
                issue = issue,
            ),
            firstStandardXmp = firstStandardXmp,
        )
    }

    fun inspectJpegXmp(
        reader: DiagnosticRandomAccessReader,
        fileSize: Long?,
        checkpoint: () -> Unit = {},
    ): JpegXmpInspection {
        val scan = inspectJpegStructure(reader, fileSize, checkpoint)
        return JpegXmpInspection(
            standardXmp = scan.firstStandardXmp,
            standardXmpCount = scan.evidence.standardXmpApp1Count,
            extendedXmpMarkerFound = scan.evidence.extendedXmpApp1Present,
        )
    }

    fun scanTailForIsoBmff(
        reader: DiagnosticRandomAccessReader,
        fileSize: Long?,
        checkpoint: () -> Unit = {},
    ): TailScanResult {
        checkpoint()
        val size = fileSize?.takeIf { it > 0L } ?: return TailScanResult(0L, null)
        val scannedBytes = minOf(size, MAX_TAIL_SCAN_BYTES)
        val scanStart = size - scannedBytes
        var offset = scanStart
        var overlap = ByteArray(0)
        var latestCandidate: Long? = null
        var inspectedCandidates = 0
        var limitReached = false
        while (offset < size && !limitReached) {
            checkpoint()
            val count = minOf(TAIL_SCAN_CHUNK_BYTES.toLong(), size - offset).toInt()
            val chunk = reader.readAt(offset, count) ?: break
            if (chunk.isEmpty()) break
            val combined = overlap + chunk
            val combinedStart = offset - overlap.size
            if (combined.size >= MIN_FTYP_PROBE_BYTES) {
                for (index in 4..combined.size - (MIN_FTYP_PROBE_BYTES - 4)) {
                    if (index % INNER_LOOP_CHECKPOINT_BYTES == 0) checkpoint()
                    if (combined[index] == 'f'.code.toByte() &&
                        combined[index + 1] == 't'.code.toByte() &&
                        combined[index + 2] == 'y'.code.toByte() &&
                        combined[index + 3] == 'p'.code.toByte()
                    ) {
                        inspectedCandidates++
                        if (inspectedCandidates > MAX_FTYP_CANDIDATES) {
                            limitReached = true
                            break
                        }
                        val boxOffset = combinedStart + index - 4L
                        if (boxOffset >= 0L && hasPlausibleFtyp(reader, boxOffset, size)) {
                            latestCandidate = boxOffset
                        }
                    }
                }
            }
            overlap = combined.takeLast(FTYP_SCAN_OVERLAP_BYTES).toByteArray()
            offset += chunk.size
        }
        return TailScanResult(scannedBytes, latestCandidate, limitReached)
    }

    private fun inspectPostEoi(
        reader: DiagnosticRandomAccessReader,
        startOffset: Long,
        lengthBytes: Long,
        checkpoint: () -> Unit,
    ): PostEoiEvidence {
        val scanBytes = minOf(lengthBytes, MAX_POST_EOI_SCAN_BYTES)
        val prefix = reader.readAt(startOffset, minOf(MAX_POST_EOI_PREFIX_BYTES, scanBytes.toInt()))
            ?: ByteArray(0)
        val signatures = linkedSetOf<String>()
        classifyPayload(prefix).forEach(signatures::add)
        var offset = 0L
        var overlap = ByteArray(0)
        var candidates = 0
        while (offset < scanBytes && candidates < MAX_POST_EOI_SIGNATURE_CANDIDATES) {
            checkpoint()
            val count = minOf(POST_EOI_SCAN_CHUNK_BYTES.toLong(), scanBytes - offset).toInt()
            val chunk = reader.readAt(startOffset + offset, count) ?: break
            if (chunk.isEmpty()) break
            val combined = overlap + chunk
            val combinedStart = offset - overlap.size
            for (index in combined.indices) {
                if (index % INNER_LOOP_CHECKPOINT_BYTES == 0) checkpoint()
                val relativeOffset = combinedStart + index
                val signature = signatureAt(combined, index)
                if (signature != null && relativeOffset >= 0L) {
                    signatures += "$signature@$relativeOffset"
                    candidates++
                    if (candidates >= MAX_POST_EOI_SIGNATURE_CANDIDATES) break
                }
                if (index >= 4 && combined.matchesAt(index, FTYP_TYPE)) {
                    val relativeBoxOffset = relativeOffset - 4L
                    val absoluteBoxOffset = startOffset + relativeBoxOffset
                    if (relativeBoxOffset >= 0L &&
                        hasPlausibleFtyp(reader, absoluteBoxOffset, startOffset + lengthBytes)
                    ) {
                        signatures += "ISOBMFF_FTYP@$relativeBoxOffset"
                        candidates++
                        if (candidates >= MAX_POST_EOI_SIGNATURE_CANDIDATES) break
                    }
                }
            }
            overlap = combined.takeLast(POST_EOI_OVERLAP_BYTES).toByteArray()
            offset += chunk.size
        }
        return PostEoiEvidence(
            lengthBytes = lengthBytes,
            scannedBytes = scanBytes,
            prefixHex = prefix.take(MAX_SEGMENT_PREFIX_BYTES).toByteArray().toHexSummary(),
            prefixAscii = prefix.take(MAX_SEGMENT_PREFIX_BYTES).toByteArray().toAsciiSummary(),
            signatures = signatures.take(MAX_POST_EOI_SIGNATURE_CANDIDATES),
            scanTruncated = scanBytes < lengthBytes ||
                candidates >= MAX_POST_EOI_SIGNATURE_CANDIDATES,
        )
    }

    private fun hasPlausibleFtyp(
        reader: DiagnosticRandomAccessReader,
        offset: Long,
        fileSize: Long,
    ): Boolean {
        val bytes = reader.readAt(offset, FTYP_HEADER_PROBE_BYTES) ?: return false
        if (bytes.size < MIN_FTYP_PROBE_BYTES) return false
        if (!bytes.copyOfRange(4, 8).contentEquals("ftyp".encodeToByteArray())) return false
        val size32 = bytes.readUInt32(0)
        val minimum: Long
        val boxSize = when (size32) {
            1L -> {
                if (bytes.size < FTYP_HEADER_PROBE_BYTES) return false
                minimum = MIN_FTYP_LARGE_BOX_BYTES.toLong()
                bytes.readUInt64(8)
            }
            0L -> return false
            else -> {
                minimum = MIN_FTYP_PROBE_BYTES.toLong()
                size32
            }
        }
        if (boxSize < minimum || boxSize > fileSize - offset) return false
        val brandOffset = if (size32 == 1L) 16 else 8
        return (brandOffset until brandOffset + 4).all { index ->
            bytes[index].toInt() and 0xff in PRINTABLE_ASCII
        }
    }
}

private const val MIN_TERMINAL_JPEG_BYTES = 4L

private class BufferedDiagnosticReader(
    private val source: DiagnosticRandomAccessReader,
    private val limit: Long,
    private val checkpoint: () -> Unit,
) {
    private var bufferStart = -1L
    private var buffer = ByteArray(0)
    var highestReadOffset: Long = 0L
        private set

    fun byteAt(offset: Long): Int? {
        if (offset < 0L || offset >= limit) return null
        if (offset < bufferStart || offset >= bufferStart + buffer.size) {
            checkpoint()
            val count = minOf(SCANNER_BUFFER_BYTES.toLong(), limit - offset).toInt()
            buffer = source.readAt(offset, count) ?: return null
            bufferStart = offset
            highestReadOffset = maxOf(highestReadOffset, offset + buffer.size)
        }
        val index = (offset - bufferStart).toInt()
        return buffer.getOrNull(index)?.toInt()?.and(0xff)
    }

    fun bytesAt(offset: Long, count: Int): ByteArray? {
        if (offset < 0L || count < 0 || offset > limit || count.toLong() > limit - offset) return null
        checkpoint()
        val bytes = source.readAt(offset, count) ?: return null
        highestReadOffset = maxOf(highestReadOffset, offset + bytes.size)
        return bytes
    }
}

private data class ParsedMarker(val offset: Long, val code: Int, val consumedBytes: Long)

private fun findNextMarker(
    input: BufferedDiagnosticReader,
    start: Long,
    limit: Long,
    checkpoint: () -> Unit,
): ParsedMarker? {
    var offset = start
    var searched = 0
    while (offset < limit && input.byteAt(offset) != 0xff) {
        if (searched % INNER_LOOP_CHECKPOINT_BYTES == 0) checkpoint()
        offset++
        searched++
    }
    return parseMarkerAt(input, offset, limit, checkpoint)
}

private fun parseMarkerAt(
    input: BufferedDiagnosticReader,
    markerOffset: Long,
    limit: Long,
    checkpoint: () -> Unit,
): ParsedMarker? {
    if (input.byteAt(markerOffset) != 0xff) return null
    var codeOffset = markerOffset + 1L
    var fillBytes = 0
    while (codeOffset < limit && input.byteAt(codeOffset) == 0xff) {
        if (fillBytes % INNER_LOOP_CHECKPOINT_BYTES == 0) checkpoint()
        codeOffset++
        fillBytes++
    }
    val code = input.byteAt(codeOffset) ?: return null
    val actualMarkerOffset = codeOffset - 1L
    return ParsedMarker(actualMarkerOffset, code, 2L)
}

private fun findMarkerInEntropy(
    input: BufferedDiagnosticReader,
    start: Long,
    limit: Long,
    checkpoint: () -> Unit,
): ParsedMarker? {
    var offset = start
    var scanned = 0
    while (offset < limit) {
        if (scanned % INNER_LOOP_CHECKPOINT_BYTES == 0) checkpoint()
        if (input.byteAt(offset) != 0xff) {
            offset++
            scanned++
            continue
        }
        val parsed = parseMarkerAt(input, offset, limit, checkpoint) ?: return null
        when {
            parsed.code == JPEG_STUFFED_ZERO -> offset = parsed.offset + parsed.consumedBytes
            parsed.code in JPEG_RESTART_MARKERS -> offset = parsed.offset + parsed.consumedBytes
            else -> return parsed
        }
    }
    return null
}

private fun recordSegment(
    recorded: MutableList<JpegSegmentEvidence>,
    evidence: JpegSegmentEvidence,
    onRecorded: () -> Unit,
    onOmitted: () -> Unit,
) {
    if (recorded.size < MAX_RECORDED_JPEG_SEGMENTS) {
        recorded += evidence
        onRecorded()
    } else {
        onOmitted()
    }
}

private fun classifyPayload(bytes: ByteArray): List<String> {
    if (bytes.isEmpty()) return emptyList()
    val classifications = linkedSetOf<String>()
    if (bytes.startsWith("JFIF\u0000".encodeToByteArray())) classifications += "JFIF"
    if (hasExifTiffHeader(bytes)) classifications += "EXIF_TIFF"
    if (bytes.startsWith(JPEG_XMP_STANDARD_HEADER)) classifications += "XMP_STANDARD"
    if (bytes.startsWith(JPEG_XMP_EXTENDED_HEADER)) classifications += "XMP_EXTENDED"
    if (bytes.startsWith(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 0x2a, 0x00)) ||
        bytes.startsWith(byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0x00, 0x2a))
    ) {
        classifications += "TIFF"
    }
    val trimmed = bytes.dropWhile { value -> value == 0.toByte() || value.toInt().toChar().isWhitespace() }
    if (trimmed.firstOrNull() == '<'.code.toByte()) classifications += "XML_LIKE"
    if (trimmed.firstOrNull() == '{'.code.toByte() ||
        trimmed.firstOrNull() == '['.code.toByte()
    ) {
        classifications += "JSON_LIKE"
    }
    signatureAt(bytes, 0)?.let(classifications::add)
    val uppercase = bytes.toString(Charsets.ISO_8859_1).uppercase(Locale.ROOT)
    DIAGNOSTIC_TEXT_TOKENS.forEach { token ->
        if (token in uppercase) classifications += "TEXT_TOKEN_$token"
    }
    return classifications.take(MAX_CLASSIFICATIONS_PER_SEGMENT)
}

private fun signatureAt(bytes: ByteArray, index: Int): String? = when {
    bytes.matchesAt(index, byteArrayOf(0xff.toByte(), 0xd8.toByte())) -> "JPEG_SOI"
    bytes.matchesAt(index, byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04)) ->
        "ZIP_LOCAL_HEADER"
    bytes.matchesAt(index, byteArrayOf(0x00, 0x00, 0x00, 0x01)) -> "MPEG_START_CODE"
    else -> null
}

private fun hasExifTiffHeader(bytes: ByteArray): Boolean {
    if (!bytes.startsWith(EXIF_HEADER) || bytes.size < EXIF_HEADER.size + 4) return false
    val tiff = bytes.copyOfRange(EXIF_HEADER.size, EXIF_HEADER.size + 4)
    return tiff.contentEquals(byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 0x2a, 0x00)) ||
        tiff.contentEquals(byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0x00, 0x2a))
}

private fun ByteArray.matchesAt(offset: Int, signature: ByteArray): Boolean =
    offset >= 0 && size - offset >= signature.size &&
        signature.indices.all { index -> this[offset + index] == signature[index] }

private fun ByteArray.startsWith(prefix: ByteArray): Boolean = matchesAt(0, prefix)

private fun ByteArray.readUInt16(offset: Int): Int {
    if (offset < 0 || size - offset < 2) return -1
    return ((this[offset].toInt() and 0xff) shl 8) or (this[offset + 1].toInt() and 0xff)
}

private fun ByteArray.readUInt32(offset: Int): Long {
    if (offset < 0 || size - offset < 4) return -1L
    return ((this[offset].toLong() and 0xffL) shl 24) or
        ((this[offset + 1].toLong() and 0xffL) shl 16) or
        ((this[offset + 2].toLong() and 0xffL) shl 8) or
        (this[offset + 3].toLong() and 0xffL)
}

private fun ByteArray.readUInt64(offset: Int): Long {
    if (offset < 0 || size - offset < 8 || (this[offset].toInt() and 0x80) != 0) return -1L
    var result = 0L
    repeat(8) { index -> result = (result shl 8) or (this[offset + index].toLong() and 0xffL) }
    return result
}

private fun ByteArray.toHexSummary(): String? = takeIf(ByteArray::isNotEmpty)?.joinToString(" ") {
    "%02X".format(Locale.ROOT, it.toInt() and 0xff)
}

private fun ByteArray.toAsciiSummary(): String? = takeIf(ByteArray::isNotEmpty)?.joinToString("") {
    val value = it.toInt() and 0xff
    if (value in PRINTABLE_ASCII) value.toChar().toString() else "."
}

private fun markerName(marker: Int): String = when (marker) {
    JPEG_START_OF_IMAGE -> "SOI"
    JPEG_END_OF_IMAGE -> "EOI"
    JPEG_START_OF_SCAN -> "SOS"
    JPEG_COMMENT -> "COM"
    JPEG_DEFINE_QUANTIZATION_TABLE -> "DQT"
    JPEG_DEFINE_HUFFMAN_TABLE -> "DHT"
    in JPEG_START_OF_FRAME_MARKERS -> "SOF${marker - 0xc0}"
    in JPEG_RESTART_MARKERS -> "RST${marker - 0xd0}"
    in JPEG_APP_MARKERS -> "APP${marker - 0xe0}"
    else -> "MARKER_${marker.toString(16).uppercase(Locale.ROOT)}"
}

private fun markerCode(marker: Int): String =
    "0xFF${marker.toString(16).padStart(2, '0').uppercase(Locale.ROOT)}"

internal const val MAX_DIAGNOSTIC_XMP_BYTES = 1_048_576
internal const val MAX_TAIL_SCAN_BYTES = 64L * 1024L * 1024L
internal const val TAIL_SCAN_CHUNK_BYTES = 64 * 1024
internal const val MAX_RECORDED_JPEG_SEGMENTS = 256
internal const val MAX_SEGMENT_PREFIX_BYTES = 24
internal const val MAX_POST_EOI_SCAN_BYTES = 64L * 1024L * 1024L
private val JPEG_XMP_STANDARD_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray()
private val JPEG_XMP_EXTENDED_HEADER =
    "http://ns.adobe.com/xmp/extension/\u0000".encodeToByteArray()
private val EXIF_HEADER = "Exif\u0000\u0000".encodeToByteArray()
private const val JPEG_STUFFED_ZERO = 0x00
private const val JPEG_TEMP = 0x01
private const val JPEG_START_OF_FRAME_MIN = 0xc0
private const val JPEG_START_OF_FRAME_MAX = 0xcf
private const val JPEG_START_OF_IMAGE = 0xd8
private const val JPEG_END_OF_IMAGE = 0xd9
private const val JPEG_START_OF_SCAN = 0xda
private const val JPEG_DEFINE_QUANTIZATION_TABLE = 0xdb
private const val JPEG_DEFINE_HUFFMAN_TABLE = 0xc4
private const val JPEG_COMMENT = 0xfe
private const val JPEG_APP1 = 0xe1
private val JPEG_RESTART_MARKERS = 0xd0..0xd7
private val JPEG_APP_MARKERS = 0xe0..0xef
private val JPEG_START_OF_FRAME_MARKERS =
    (JPEG_START_OF_FRAME_MIN..JPEG_START_OF_FRAME_MAX).filterNot { it in setOf(0xc4, 0xc8, 0xcc) }
private const val MAX_JPEG_SEGMENTS = 4_096
private const val MAX_JPEG_FILE_SCAN_BYTES = 128L * 1024L * 1024L
private const val MAX_APP_SIGNATURE_BYTES_PER_SEGMENT = 65_533
private const val MAX_APP_SIGNATURE_BYTES_TOTAL = 2L * 1024L * 1024L
private const val SCANNER_BUFFER_BYTES = 64 * 1024
private const val INNER_LOOP_CHECKPOINT_BYTES = 4_096
private const val MAX_FTYP_CANDIDATES = 256
private const val FTYP_SCAN_OVERLAP_BYTES = 16
private const val MIN_FTYP_PROBE_BYTES = 16
private const val FTYP_HEADER_PROBE_BYTES = 20
private const val MIN_FTYP_LARGE_BOX_BYTES = 24
private const val MAX_POST_EOI_PREFIX_BYTES = 64
private const val POST_EOI_SCAN_CHUNK_BYTES = 64 * 1024
private const val POST_EOI_OVERLAP_BYTES = 16
private const val MAX_POST_EOI_SIGNATURE_CANDIDATES = 32
private const val MAX_CLASSIFICATIONS_PER_SEGMENT = 12
private val PRINTABLE_ASCII = 0x20..0x7e
private val DIAGNOSTIC_TEXT_TOKENS = listOf("SAMSUNG", "MOTION", "MICROVIDEO", "VIDEO")
private val FTYP_TYPE = "ftyp".encodeToByteArray()
