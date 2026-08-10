package com.morbee.galaxyphotoinspector.data.metadata

internal fun interface DiagnosticRandomAccessReader {
    fun readAt(offset: Long, byteCount: Int): ByteArray?
}

internal data class JpegXmpInspection(
    val standardXmp: ByteArray? = null,
    val standardXmpCount: Int = 0,
    val extendedXmpMarkerFound: Boolean = false,
)

internal data class TailScanResult(
    val scannedBytes: Long,
    val ftypOffset: Long?,
)

/** Bounded, pure scanners. Callers supply random-access reads and a cancellation checkpoint. */
internal object MotionPhotoDiagnosticScanner {
    fun inspectJpegXmp(
        reader: DiagnosticRandomAccessReader,
        fileSize: Long?,
        checkpoint: () -> Unit = {},
    ): JpegXmpInspection {
        checkpoint()
        val size = fileSize?.takeIf { it > 0L } ?: return JpegXmpInspection()
        val signature = reader.readAt(0L, 2) ?: return JpegXmpInspection()
        if (!signature.contentEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte()))) {
            return JpegXmpInspection()
        }
        val scanLimit = minOf(size, MAX_JPEG_HEADER_SCAN_BYTES)
        var offset = 2L
        var segments = 0
        var standardXmp: ByteArray? = null
        var standardXmpCount = 0
        var extendedFound = false
        while (offset < scanLimit && segments < MAX_JPEG_SEGMENTS) {
            checkpoint()
            var markerPrefix = reader.readByte(offset) ?: break
            var markerSearchBytes = 0
            while (offset < scanLimit && markerPrefix != 0xff) {
                if (markerSearchBytes % JPEG_MARKER_SEARCH_CHECKPOINT_BYTES == 0) checkpoint()
                offset++
                markerSearchBytes++
                markerPrefix = reader.readByte(offset) ?: break
            }
            if (markerPrefix != 0xff) break
            while (offset < scanLimit && reader.readByte(offset) == 0xff) offset++
            val marker = reader.readByte(offset) ?: break
            offset++
            if (marker == JPEG_START_OF_SCAN || marker == JPEG_END_OF_IMAGE) break
            if (marker == JPEG_START_OF_IMAGE || marker == JPEG_TEMP || marker in JPEG_RESTART_MARKERS) {
                continue
            }
            val lengthBytes = reader.readAt(offset, 2) ?: break
            if (lengthBytes.size < 2) break
            val segmentLength = ((lengthBytes[0].toInt() and 0xff) shl 8) or
                (lengthBytes[1].toInt() and 0xff)
            if (segmentLength < 2) break
            val payloadOffset = offset + 2L
            val payloadLength = segmentLength - 2
            if (payloadOffset > size || payloadLength.toLong() > size - payloadOffset) break
            if (payloadOffset > scanLimit || payloadLength.toLong() > scanLimit - payloadOffset) break
            if (marker == JPEG_APP1) {
                val prefixLength = minOf(payloadLength, JPEG_XMP_EXTENDED_HEADER.size)
                val prefix = reader.readAt(payloadOffset, prefixLength)
                if (prefix != null) {
                    if (prefix.startsWith(JPEG_XMP_STANDARD_HEADER)) {
                        standardXmpCount++
                        val xmpLength = payloadLength - JPEG_XMP_STANDARD_HEADER.size
                        if (standardXmp == null && xmpLength in 1..MAX_DIAGNOSTIC_XMP_BYTES) {
                            checkpoint()
                            val candidate = reader.readAt(
                                payloadOffset + JPEG_XMP_STANDARD_HEADER.size,
                                xmpLength,
                            )
                            if (candidate?.size == xmpLength) standardXmp = candidate
                        }
                    }
                    if (prefix.startsWith(JPEG_XMP_EXTENDED_HEADER)) extendedFound = true
                }
            }
            offset = payloadOffset + payloadLength
            segments++
        }
        return JpegXmpInspection(standardXmp, standardXmpCount, extendedFound)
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
        while (offset < size) {
            checkpoint()
            val count = minOf(TAIL_SCAN_CHUNK_BYTES.toLong(), size - offset).toInt()
            val chunk = reader.readAt(offset, count) ?: break
            if (chunk.isEmpty()) break
            val combined = overlap + chunk
            val combinedStart = offset - overlap.size
            if (combined.size >= MIN_FTYP_PROBE_BYTES) {
                for (index in 4..combined.size - (MIN_FTYP_PROBE_BYTES - 4)) {
                    if (combined[index] == 'f'.code.toByte() &&
                        combined[index + 1] == 't'.code.toByte() &&
                        combined[index + 2] == 'y'.code.toByte() &&
                        combined[index + 3] == 'p'.code.toByte()
                    ) {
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
        return TailScanResult(scannedBytes, latestCandidate)
    }

    private fun hasPlausibleFtyp(
        reader: DiagnosticRandomAccessReader,
        offset: Long,
        fileSize: Long,
    ): Boolean {
        val bytes = reader.readAt(offset, MIN_FTYP_PROBE_BYTES) ?: return false
        if (bytes.size < MIN_FTYP_PROBE_BYTES) return false
        val boxSize = bytes.readUInt32(0)
        if (boxSize < MIN_FTYP_PROBE_BYTES || boxSize > fileSize - offset) return false
        if (!bytes.copyOfRange(4, 8).contentEquals("ftyp".encodeToByteArray())) return false
        return (8 until 12).all { index -> bytes[index].toInt() and 0xff in 0x20..0x7e }
    }
}

private fun DiagnosticRandomAccessReader.readByte(offset: Long): Int? =
    readAt(offset, 1)?.firstOrNull()?.toInt()?.and(0xff)

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }

private fun ByteArray.readUInt32(offset: Int): Long {
    if (offset < 0 || size - offset < 4) return -1L
    return ((this[offset].toLong() and 0xffL) shl 24) or
        ((this[offset + 1].toLong() and 0xffL) shl 16) or
        ((this[offset + 2].toLong() and 0xffL) shl 8) or
        (this[offset + 3].toLong() and 0xffL)
}

internal const val MAX_DIAGNOSTIC_XMP_BYTES = 1_048_576
internal const val MAX_TAIL_SCAN_BYTES = 64L * 1024L * 1024L
internal const val TAIL_SCAN_CHUNK_BYTES = 64 * 1024
private val JPEG_XMP_STANDARD_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray()
private val JPEG_XMP_EXTENDED_HEADER =
    "http://ns.adobe.com/xmp/extension/\u0000".encodeToByteArray()
private const val JPEG_START_OF_IMAGE = 0xd8
private const val JPEG_END_OF_IMAGE = 0xd9
private const val JPEG_START_OF_SCAN = 0xda
private const val JPEG_APP1 = 0xe1
private const val JPEG_TEMP = 0x01
private val JPEG_RESTART_MARKERS = 0xd0..0xd7
private const val MAX_JPEG_SEGMENTS = 4_096
private const val MAX_JPEG_HEADER_SCAN_BYTES = 16L * 1024L * 1024L
private const val JPEG_MARKER_SEARCH_CHECKPOINT_BYTES = 4_096
private const val FTYP_SCAN_OVERLAP_BYTES = 16
private const val MIN_FTYP_PROBE_BYTES = 16
