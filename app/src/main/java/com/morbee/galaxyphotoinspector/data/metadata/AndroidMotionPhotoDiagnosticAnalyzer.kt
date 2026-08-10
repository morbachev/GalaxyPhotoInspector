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
                    val operationContext = currentCoroutineContext()
                    val fileDescriptor = parcelFileDescriptor.fileDescriptor
                    val reader = DiagnosticRandomAccessReader { offset, count ->
                        readAt(fileDescriptor, offset, count)
                    }
                    val checkpoint = { operationContext.ensureActive() }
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
                        MotionPhotoDiagnosticScanner.inspectJpegXmp(
                            reader,
                            actualSize,
                            checkpoint,
                        )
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
                    val tailScan = MotionPhotoDiagnosticScanner.scanTailForIsoBmff(
                        reader,
                        actualSize,
                        checkpoint,
                    )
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
                            if (jpegXmp.standardXmpCount > 1) {
                                add("標準JPEG APP1 XMPを複数検出しました。先頭候補だけを追加診断に使用しました。")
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

private fun ExifInterface.attribute(tag: String): String? =
    getAttribute(tag)?.trim()?.takeIf(String::isNotEmpty)

private const val XMP_SOURCE_EXIF_INTERFACE = "ExifInterface.TAG_XMP"
private const val XMP_SOURCE_JPEG_APP1 = "JPEG APP1 standard XMP"
