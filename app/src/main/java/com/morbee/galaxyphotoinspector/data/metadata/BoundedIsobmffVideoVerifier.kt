package com.morbee.galaxyphotoinspector.data.metadata

/**
 * Reads only bounded ISOBMFF box headers and the small fields needed to prove a video track.
 * It never reads mdat payload bytes and fails closed on malformed sizes, bounds or limits.
 */
internal object BoundedIsobmffVideoVerifier {
    fun verify(
        reader: DiagnosticRandomAccessReader,
        offset: Long,
        length: Long,
        checkpoint: () -> Unit = {},
    ): IsobmffVideoVerification {
        val end = checkedEnd(offset, length)
            ?: return IsobmffVideoVerification(issue = "VIDEO_BOUNDS_INVALID")
        val state = ParseState(reader, checkpoint)
        val topLevel = state.readChildren(offset, end, depth = 0, path = emptyList())
            ?: return state.result(issue = state.issue ?: "VIDEO_BOX_STRUCTURE_MALFORMED")
        val ftyp = topLevel.firstOrNull()?.type == FTYP && state.ftypValid
        val moov = topLevel.any { it.type == MOOV }
        val mdat = topLevel.any { it.type == MDAT }
        val issue = when {
            !ftyp -> "FTYP_NOT_CONFIRMED"
            !moov -> "MOOV_NOT_FOUND"
            !mdat -> "MDAT_NOT_FOUND"
            !state.videoTrackConfirmed -> "VIDEO_TRACK_NOT_FOUND"
            else -> null
        }
        return state.result(
            structureValid = issue == null,
            ftypPresent = ftyp,
            moovPresent = moov,
            mdatPresent = mdat,
            issue = issue,
        )
    }

    private class ParseState(
        private val reader: DiagnosticRandomAccessReader,
        private val checkpoint: () -> Unit,
    ) {
        var issue: String? = null
            private set
        var boxCount = 0
            private set
        var trackCount = 0
            private set
        var ftypValid = false
            private set
        var videoTrackConfirmed = false
            private set
        private val sampleEntries = linkedSetOf<String>()

        fun readChildren(
            start: Long,
            end: Long,
            depth: Int,
            path: List<String>,
        ): List<Box>? {
            if (depth > MAX_NESTING_DEPTH || start < 0L || end < start) {
                issue = "VIDEO_BOX_LIMIT_EXCEEDED"
                return null
            }
            val boxes = ArrayList<Box>()
            var cursor = start
            while (cursor < end) {
                checkpoint()
                if (++boxCount > MAX_BOX_COUNT) {
                    issue = "VIDEO_BOX_LIMIT_EXCEEDED"
                    return null
                }
                val header = reader.readAt(cursor, LARGE_HEADER_BYTES)
                    ?.takeIf { it.size >= HEADER_BYTES }
                    ?: return fail("VIDEO_BOX_HEADER_READ_FAILED")
                val type = header.asciiType(4) ?: return fail("VIDEO_BOX_TYPE_INVALID")
                val size32 = header.uint32(0)
                val headerBytes: Long
                val size: Long
                when (size32) {
                    0L -> {
                        headerBytes = HEADER_BYTES.toLong()
                        size = end - cursor
                    }
                    1L -> {
                        if (header.size < LARGE_HEADER_BYTES) {
                            return fail("VIDEO_LARGE_BOX_HEADER_READ_FAILED")
                        }
                        headerBytes = LARGE_HEADER_BYTES.toLong()
                        size = header.uint64(8) ?: return fail("VIDEO_BOX_SIZE_INVALID")
                    }
                    else -> {
                        headerBytes = HEADER_BYTES.toLong()
                        size = size32
                    }
                }
                val boxEnd = checkedEnd(cursor, size)
                    ?: return fail("VIDEO_BOX_SIZE_INVALID")
                if (size < headerBytes || boxEnd > end || (size32 == 0L && boxEnd != end)) {
                    return fail("VIDEO_BOX_BOUNDS_INVALID")
                }
                val box = Box(type, cursor + headerBytes, boxEnd)
                boxes += box
                when (type) {
                    FTYP -> inspectFtyp(box)
                    MOOV -> if (path.isEmpty()) {
                        readChildren(box.payloadStart, box.end, depth + 1, path + type)
                            ?: return null
                    }
                    TRAK -> if (path.lastOrNull() == MOOV) {
                        if (++trackCount > MAX_TRACK_COUNT) {
                            return fail("VIDEO_TRACK_LIMIT_EXCEEDED")
                        }
                        readChildren(box.payloadStart, box.end, depth + 1, path + type)
                            ?: return null
                    }
                    MDIA -> if (path.lastOrNull() == TRAK) {
                        readChildren(box.payloadStart, box.end, depth + 1, path + type)
                            ?: return null
                    }
                    HDLR -> if (path.takeLast(3) == VIDEO_HANDLER_PATH) inspectHandler(box)
                    STSD -> inspectSampleDescriptions(box)
                }
                cursor = boxEnd
            }
            if (cursor != end) return fail("VIDEO_BOX_LAYOUT_INCOMPLETE")
            return boxes
        }

        private fun inspectFtyp(box: Box) {
            if (box.end - box.payloadStart < FTYP_MIN_PAYLOAD_BYTES) return
            val brand = reader.readAt(box.payloadStart, 4)?.takeIf { it.size == 4 } ?: return
            ftypValid = brand.all { (it.toInt() and 0xff) in PRINTABLE_ASCII }
        }

        private fun inspectHandler(box: Box) {
            // FullBox version/flags (4), pre_defined (4), handler_type (4).
            if (box.end - box.payloadStart < HANDLER_PREFIX_BYTES) return
            val bytes = reader.readAt(box.payloadStart, HANDLER_PREFIX_BYTES)
                ?.takeIf { it.size == HANDLER_PREFIX_BYTES } ?: return
            if (bytes.asciiType(8) == VIDEO_HANDLER) videoTrackConfirmed = true
        }

        private fun inspectSampleDescriptions(box: Box) {
            // Optional supporting evidence only. A valid `vide` handler remains the proof.
            if (box.end - box.payloadStart < STSD_PREFIX_BYTES) return
            val prefix = reader.readAt(box.payloadStart, STSD_PREFIX_BYTES)
                ?.takeIf { it.size == STSD_PREFIX_BYTES } ?: return
            val entryCount = prefix.uint32(4)
            if (entryCount <= 0L || entryCount > MAX_SAMPLE_ENTRY_COUNT) return
            var cursor = box.payloadStart + STSD_PREFIX_BYTES
            repeat(entryCount.toInt()) {
                checkpoint()
                val header = reader.readAt(cursor, HEADER_BYTES)
                    ?.takeIf { it.size == HEADER_BYTES } ?: return
                val size = header.uint32(0)
                val type = header.asciiType(4) ?: return
                val entryEnd = checkedEnd(cursor, size) ?: return
                if (size < HEADER_BYTES || entryEnd > box.end) return
                if (type in KNOWN_VIDEO_SAMPLE_ENTRIES) sampleEntries += type
                cursor = entryEnd
            }
        }

        fun result(
            structureValid: Boolean = false,
            ftypPresent: Boolean = false,
            moovPresent: Boolean = false,
            mdatPresent: Boolean = false,
            issue: String?,
        ) = IsobmffVideoVerification(
            structureValid = structureValid,
            ftypPresent = ftypPresent,
            moovPresent = moovPresent,
            mdatPresent = mdatPresent,
            videoTrackConfirmed = videoTrackConfirmed,
            knownVideoSampleEntries = sampleEntries.toList(),
            boxCount = boxCount,
            issue = issue,
        )

        private fun <T> fail(message: String): T? {
            issue = message
            return null
        }
    }
}

internal data class IsobmffVideoVerification(
    val structureValid: Boolean = false,
    val ftypPresent: Boolean = false,
    val moovPresent: Boolean = false,
    val mdatPresent: Boolean = false,
    val videoTrackConfirmed: Boolean = false,
    val knownVideoSampleEntries: List<String> = emptyList(),
    val boxCount: Int = 0,
    val issue: String? = null,
)

private data class Box(val type: String, val payloadStart: Long, val end: Long)

private fun checkedEnd(offset: Long, length: Long): Long? =
    if (offset < 0L || length <= 0L || offset > Long.MAX_VALUE - length) null else offset + length

private fun ByteArray.uint32(offset: Int): Long =
    ((this[offset].toLong() and 0xffL) shl 24) or
        ((this[offset + 1].toLong() and 0xffL) shl 16) or
        ((this[offset + 2].toLong() and 0xffL) shl 8) or
        (this[offset + 3].toLong() and 0xffL)

private fun ByteArray.uint64(offset: Int): Long? {
    if ((this[offset].toInt() and 0x80) != 0) return null
    var value = 0L
    repeat(8) { index -> value = (value shl 8) or (this[offset + index].toLong() and 0xffL) }
    return value
}

private fun ByteArray.asciiType(offset: Int): String? {
    if (size - offset < 4) return null
    val bytes = copyOfRange(offset, offset + 4)
    if (!bytes.all { (it.toInt() and 0xff) in PRINTABLE_ASCII }) return null
    return bytes.toString(Charsets.US_ASCII)
}

private const val HEADER_BYTES = 8
private const val LARGE_HEADER_BYTES = 16
private const val HANDLER_PREFIX_BYTES = 12
private const val STSD_PREFIX_BYTES = 8
private const val FTYP_MIN_PAYLOAD_BYTES = 8L
private const val MAX_BOX_COUNT = 2_048
private const val MAX_NESTING_DEPTH = 8
private const val MAX_TRACK_COUNT = 64
private const val MAX_SAMPLE_ENTRY_COUNT = 64L
private val PRINTABLE_ASCII = 0x20..0x7e
private const val FTYP = "ftyp"
private const val MOOV = "moov"
private const val MDAT = "mdat"
private const val TRAK = "trak"
private const val MDIA = "mdia"
private const val HDLR = "hdlr"
private const val STSD = "stsd"
private const val VIDEO_HANDLER = "vide"
private val VIDEO_HANDLER_PATH = listOf(MOOV, TRAK, MDIA)
private val KNOWN_VIDEO_SAMPLE_ENTRIES = setOf("avc1", "avc3", "hvc1", "hev1", "av01")
