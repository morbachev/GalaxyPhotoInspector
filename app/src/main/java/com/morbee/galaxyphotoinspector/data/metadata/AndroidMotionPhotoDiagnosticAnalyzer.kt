package com.morbee.galaxyphotoinspector.data.metadata

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import com.morbee.galaxyphotoinspector.domain.analysis.MotionPhotoDiagnosticAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.MotionXmpSourceInfo
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Reads only the explicitly selected document and returns bounded, text-only diagnostics. */
class AndroidMotionPhotoDiagnosticAnalyzer(
    private val contentResolver: ContentResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MotionPhotoDiagnosticAnalyzer {
    override suspend fun diagnose(photo: PhotoMetadata): MotionPhotoDiagnostic =
        withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()
            val cancellationSignal = CancellationSignal()
            val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) cancellationSignal.cancel()
            }
            try {
                val uri = Uri.parse(photo.documentUri)
                val currentDocument = readCurrentDocumentInfo(uri, cancellationSignal)
                val descriptor = contentResolver.openFileDescriptor(
                    uri,
                    "r",
                    cancellationSignal,
                ) ?: throw IOException("The selected document could not be opened for diagnosis.")
                descriptor.use { parcelFileDescriptor ->
                    val fileDescriptor = parcelFileDescriptor.fileDescriptor
                    val actualSize = runCatching { Os.fstat(fileDescriptor).st_size }
                        .getOrNull()
                        ?.takeIf { it > 0L }
                        ?: currentDocument.sizeBytes
                        ?: photo.sizeBytes
                    val actualMimeType = currentDocument.mimeType
                        ?: contentResolver.getType(uri)
                        ?: photo.mimeType
                    val exif = ExifInterface(fileDescriptor)
                    val exifXmp = exif.getAttributeBytes(ExifInterface.TAG_XMP)
                    val currentResult = MotionPhotoDetector.detect(
                        xmp = exifXmp,
                        fileMimeType = actualMimeType,
                        fileSizeBytes = actualSize,
                        readAt = { offset, count -> readAt(fileDescriptor, offset, count) },
                    )
                    currentCoroutineContext().ensureActive()

                    val jpegXmp = if (actualMimeType.equals("image/jpeg", ignoreCase = true)) {
                        readStandardJpegXmp(fileDescriptor, actualSize)
                    } else {
                        JpegXmpInspection()
                    }
                    val app1Xmp = jpegXmp.standardXmp
                        ?.takeUnless { bytes -> exifXmp?.contentEquals(bytes) == true }
                    val alternateResult = app1Xmp?.let { bytes ->
                        MotionPhotoDetector.detect(
                            xmp = bytes,
                            fileMimeType = actualMimeType,
                            fileSizeBytes = actualSize,
                            readAt = { offset, count -> readAt(fileDescriptor, offset, count) },
                        )
                    }
                    val tailScan = scanTailForIsoBmff(fileDescriptor, actualSize)
                    currentCoroutineContext().ensureActive()

                    MotionPhotoDiagnostic(
                        documentUri = photo.documentUri,
                        displayName = currentDocument.displayName ?: photo.displayName,
                        mimeType = actualMimeType,
                        fileSizeBytes = actualSize,
                        exifMake = exif.attribute(ExifInterface.TAG_MAKE),
                        exifModel = exif.attribute(ExifInterface.TAG_MODEL),
                        exifSoftware = exif.attribute(ExifInterface.TAG_SOFTWARE),
                        xmpSources = buildList {
                            exifXmp?.let { bytes ->
                                add(
                                    MotionXmpSourceInfo(
                                        source = XMP_SOURCE_EXIF_INTERFACE,
                                        sizeBytes = bytes.size,
                                        selectedForCurrentDetection = true,
                                    )
                                )
                            }
                            jpegXmp.standardXmp?.let { bytes ->
                                add(
                                    MotionXmpSourceInfo(
                                        source = XMP_SOURCE_JPEG_APP1,
                                        sizeBytes = bytes.size,
                                        selectedForCurrentDetection = false,
                                    )
                                )
                            }
                        },
                        currentStatus = currentResult.status,
                        currentReason = currentResult.reason,
                        currentEvidence = currentResult.evidence,
                        alternateJpegApp1Status = alternateResult?.status,
                        alternateJpegApp1Reason = alternateResult?.reason,
                        alternateJpegApp1Evidence = alternateResult?.evidence,
                        boundedTailScanBytes = tailScan.scannedBytes,
                        tailIsobmffOffset = tailScan.ftypOffset,
                        notes = buildList {
                            if (exifXmp == null) add("ExifInterface.TAG_XMP は取得できませんでした。")
                            if (app1Xmp != null) {
                                add("ExifInterfaceの結果と異なる標準JPEG APP1 XMPを検出しました。")
                            }
                            if (jpegXmp.extendedXmpMarkerFound) {
                                add("JPEG Extended XMP markerを検出しましたが、結合解析は未対応です。")
                            }
                            if (actualMimeType.equals("image/heic", true) ||
                                actualMimeType.equals("image/avif", true)
                            ) {
                                add("HEIC/AVIF内の別XMP item/box探索は未対応です。")
                            }
                            if (tailScan.ftypOffset != null) {
                                add("末尾側の限定走査で構造上妥当なftyp box候補を検出しました。判定根拠には単独使用していません。")
                            }
                            if (currentDocument.displayName != null &&
                                currentDocument.displayName != photo.displayName
                            ) {
                                add("解析時から表示名が変わっています。現在のProvider情報を表示しています。")
                            }
                            if (currentDocument.mimeType != null &&
                                currentDocument.mimeType != photo.mimeType
                            ) {
                                add("解析時からMIMEタイプが変わっています。現在のProvider情報で診断しました。")
                            }
                        },
                    )
                }
            } finally {
                cancellationHandle?.dispose()
            }
        }

    private fun readCurrentDocumentInfo(
        uri: Uri,
        cancellationSignal: CancellationSignal,
    ): CurrentDocumentInfo = try {
        contentResolver.query(
            uri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            ),
            null,
            null,
            null,
            cancellationSignal,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use CurrentDocumentInfo()
            CurrentDocumentInfo(
                displayName = cursor.optionalString(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                ),
                mimeType = cursor.optionalString(DocumentsContract.Document.COLUMN_MIME_TYPE),
                sizeBytes = cursor.optionalLong(DocumentsContract.Document.COLUMN_SIZE),
            )
        } ?: CurrentDocumentInfo()
    } catch (_: Exception) {
        if (cancellationSignal.isCanceled) {
            throw CancellationException("Motion Photo diagnosis was cancelled.")
        }
        CurrentDocumentInfo()
    }
}

private data class CurrentDocumentInfo(
    val displayName: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
)

private fun android.database.Cursor.optionalString(columnName: String): String? {
    val index = getColumnIndex(columnName)
    return if (index < 0 || isNull(index)) null else getString(index)
}

private fun android.database.Cursor.optionalLong(columnName: String): Long? {
    val index = getColumnIndex(columnName)
    return if (index < 0 || isNull(index)) null else getLong(index)
}

private data class JpegXmpInspection(
    val standardXmp: ByteArray? = null,
    val extendedXmpMarkerFound: Boolean = false,
)

private data class TailScanResult(
    val scannedBytes: Long,
    val ftypOffset: Long?,
)

private fun readStandardJpegXmp(
    fileDescriptor: java.io.FileDescriptor,
    fileSize: Long?,
): JpegXmpInspection {
    val size = fileSize?.takeIf { it > 0L } ?: return JpegXmpInspection()
    val signature = readAt(fileDescriptor, 0L, 2) ?: return JpegXmpInspection()
    if (!signature.contentEquals(byteArrayOf(0xff.toByte(), 0xd8.toByte()))) {
        return JpegXmpInspection()
    }
    val scanLimit = minOf(size, MAX_JPEG_HEADER_SCAN_BYTES)
    var offset = 2L
    var segments = 0
    var extendedFound = false
    while (offset < scanLimit && segments < MAX_JPEG_SEGMENTS) {
        var markerPrefix = readByte(fileDescriptor, offset) ?: break
        while (offset < scanLimit && markerPrefix != 0xff) {
            offset++
            markerPrefix = readByte(fileDescriptor, offset) ?: break
        }
        if (markerPrefix != 0xff) break
        while (offset < scanLimit && readByte(fileDescriptor, offset) == 0xff) offset++
        val marker = readByte(fileDescriptor, offset) ?: break
        offset++
        if (marker == JPEG_START_OF_SCAN || marker == JPEG_END_OF_IMAGE) break
        if (marker == JPEG_START_OF_IMAGE || marker == JPEG_TEMP || marker in JPEG_RESTART_MARKERS) {
            continue
        }
        val lengthBytes = readAt(fileDescriptor, offset, 2) ?: break
        if (lengthBytes.size < 2) break
        val segmentLength = ((lengthBytes[0].toInt() and 0xff) shl 8) or
            (lengthBytes[1].toInt() and 0xff)
        if (segmentLength < 2) break
        val payloadOffset = offset + 2L
        val payloadLength = segmentLength - 2
        if (payloadOffset + payloadLength > size) break
        if (marker == JPEG_APP1) {
            val prefixLength = minOf(payloadLength, JPEG_XMP_EXTENDED_HEADER.size)
            val prefix = readAt(fileDescriptor, payloadOffset, prefixLength)
            if (prefix != null) {
                if (prefix.startsWith(JPEG_XMP_STANDARD_HEADER)) {
                    val xmpLength = payloadLength - JPEG_XMP_STANDARD_HEADER.size
                    if (xmpLength in 1..MAX_DIAGNOSTIC_XMP_BYTES) {
                        val xmp = readAt(
                            fileDescriptor,
                            payloadOffset + JPEG_XMP_STANDARD_HEADER.size,
                            xmpLength,
                        )
                        if (xmp?.size == xmpLength) {
                            return JpegXmpInspection(xmp, extendedFound)
                        }
                    }
                }
                if (prefix.startsWith(JPEG_XMP_EXTENDED_HEADER)) extendedFound = true
            }
        }
        offset = payloadOffset + payloadLength
        segments++
    }
    return JpegXmpInspection(extendedXmpMarkerFound = extendedFound)
}

private fun scanTailForIsoBmff(
    fileDescriptor: java.io.FileDescriptor,
    fileSize: Long?,
): TailScanResult {
    val size = fileSize?.takeIf { it > 0L } ?: return TailScanResult(0L, null)
    val scannedBytes = minOf(size, MAX_TAIL_SCAN_BYTES)
    val scanStart = size - scannedBytes
    var offset = scanStart
    var overlap = ByteArray(0)
    var latestCandidate: Long? = null
    while (offset < size) {
        val count = minOf(TAIL_SCAN_CHUNK_BYTES.toLong(), size - offset).toInt()
        val chunk = readAt(fileDescriptor, offset, count) ?: break
        val combined = overlap + chunk
        val combinedStart = offset - overlap.size
        for (index in 4..combined.size - MIN_FTYP_PROBE_BYTES) {
            if (combined[index] == 'f'.code.toByte() &&
                combined[index + 1] == 't'.code.toByte() &&
                combined[index + 2] == 'y'.code.toByte() &&
                combined[index + 3] == 'p'.code.toByte()
            ) {
                val boxOffset = combinedStart + index - 4L
                if (boxOffset > 0L && hasPlausibleFtyp(fileDescriptor, boxOffset, size)) {
                    latestCandidate = boxOffset
                }
            }
        }
        overlap = combined.takeLast(FTYP_SCAN_OVERLAP_BYTES).toByteArray()
        offset += chunk.size
        if (chunk.isEmpty()) break
    }
    return TailScanResult(scannedBytes, latestCandidate)
}

private fun hasPlausibleFtyp(
    fileDescriptor: java.io.FileDescriptor,
    offset: Long,
    fileSize: Long,
): Boolean {
    val bytes = readAt(fileDescriptor, offset, MIN_FTYP_PROBE_BYTES) ?: return false
    if (bytes.size < MIN_FTYP_PROBE_BYTES) return false
    val boxSize = bytes.readUInt32(0)
    if (boxSize < MIN_FTYP_PROBE_BYTES || offset + boxSize > fileSize) return false
    if (!bytes.copyOfRange(4, 8).contentEquals("ftyp".encodeToByteArray())) return false
    return (8 until 12).all { index -> bytes[index].toInt() and 0xff in 0x20..0x7e }
}

private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
    size >= prefix.size && prefix.indices.all { index -> this[index] == prefix[index] }

private fun ByteArray.readUInt32(offset: Int): Long {
    if (offset < 0 || size - offset < 4) return -1L
    return ((this[offset].toLong() and 0xffL) shl 24) or
        ((this[offset + 1].toLong() and 0xffL) shl 16) or
        ((this[offset + 2].toLong() and 0xffL) shl 8) or
        (this[offset + 3].toLong() and 0xffL)
}

private fun readByte(fileDescriptor: java.io.FileDescriptor, offset: Long): Int? =
    readAt(fileDescriptor, offset, 1)?.firstOrNull()?.toInt()?.and(0xff)

private fun ExifInterface.attribute(tag: String): String? =
    getAttribute(tag)?.trim()?.takeIf(String::isNotEmpty)

private val JPEG_XMP_STANDARD_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".encodeToByteArray()
private val JPEG_XMP_EXTENDED_HEADER =
    "http://ns.adobe.com/xmp/extension/\u0000".encodeToByteArray()
private const val XMP_SOURCE_EXIF_INTERFACE = "ExifInterface.TAG_XMP"
private const val XMP_SOURCE_JPEG_APP1 = "JPEG APP1 standard XMP"
private const val JPEG_START_OF_IMAGE = 0xd8
private const val JPEG_END_OF_IMAGE = 0xd9
private const val JPEG_START_OF_SCAN = 0xda
private const val JPEG_APP1 = 0xe1
private const val JPEG_TEMP = 0x01
private val JPEG_RESTART_MARKERS = 0xd0..0xd7
private const val MAX_JPEG_SEGMENTS = 4_096
private const val MAX_JPEG_HEADER_SCAN_BYTES = 16L * 1024L * 1024L
private const val MAX_DIAGNOSTIC_XMP_BYTES = 1_048_576
private const val MAX_TAIL_SCAN_BYTES = 64L * 1024L * 1024L
private const val TAIL_SCAN_CHUNK_BYTES = 64 * 1024
private const val FTYP_SCAN_OVERLAP_BYTES = 16
private const val MIN_FTYP_PROBE_BYTES = 16
