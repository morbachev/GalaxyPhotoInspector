package com.morbee.galaxyphotoinspector.data.metadata

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import com.morbee.galaxyphotoinspector.domain.analysis.MotionPhotoDiagnosticAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.MotionXmpSourceInfo
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Reads only the selected document, its public provider row, and siblings inside the selected tree. */
class AndroidMotionPhotoDiagnosticAnalyzer(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MotionPhotoDiagnosticAnalyzer {
    private val applicationContext = context.applicationContext
    private val contentResolver = applicationContext.contentResolver
    private val providerInspector = AndroidDiagnosticProviderInspector(applicationContext)
    private val relatedFileInspector = AndroidRelatedFileInspector(contentResolver)

    override suspend fun diagnose(
        photo: PhotoMetadata,
        selectedTree: TreeReference,
    ): MotionPhotoDiagnostic = withContext(ioDispatcher) {
        val operationContext = currentCoroutineContext()
        operationContext.ensureActive()
        val cancellationSignal = CancellationSignal()
        val cancellationHandle = operationContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) cancellationSignal.cancel()
        }
        try {
            val uri = Uri.parse(photo.documentUri)
            val treeUri = Uri.parse(selectedTree.value)
            if (!isDiagnosticDocumentInsideSelectedTree(treeUri, uri, photo.documentId)) {
                throw SecurityException("Diagnostic target is outside the selected tree.")
            }
            val currentDocument = readCurrentDocumentInfo(uri, cancellationSignal)
            val descriptor = contentResolver.openFileDescriptor(
                uri,
                "r",
                cancellationSignal,
            ) ?: throw IOException("The selected document could not be opened for diagnosis.")
            descriptor.use { parcelFileDescriptor ->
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

                val exifResult = runCatching { ExifInterface(fileDescriptor) }
                val exif = exifResult.getOrNull()
                val exifXmp = exif?.getAttributeBytes(ExifInterface.TAG_XMP)
                val exifMake = exif?.attribute(ExifInterface.TAG_MAKE)
                val exifModel = exif?.attribute(ExifInterface.TAG_MODEL)
                val exifSoftware = exif?.attribute(ExifInterface.TAG_SOFTWARE)

                // Standard / Google Motion Photo Format path. This remains independent.
                val standardResult = MotionPhotoDetector.detect(
                    xmp = exifXmp,
                    fileMimeType = actualMimeType,
                    fileSizeBytes = actualSize,
                    readAt = { offset, count -> readAt(fileDescriptor, offset, count) },
                )
                checkpoint()

                val jpegScan = if (actualMimeType.equals("image/jpeg", ignoreCase = true)) {
                    MotionPhotoDiagnosticScanner.inspectJpegStructure(
                        reader,
                        actualSize,
                        checkpoint,
                    )
                } else {
                    JpegStructureScan(
                        evidence = JpegStructureEvidence(issue = "NOT_JPEG"),
                    )
                }
                val app1Xmp = jpegScan.firstStandardXmp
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
                checkpoint()

                val providerInspection = providerInspector.inspect(
                    documentUri = uri,
                    cancellationSignal = cancellationSignal,
                    checkpoint = checkpoint,
                )
                val providerXmpResult = providerInspection.providerXmp?.let { providerXmp ->
                    MotionPhotoDetector.detect(
                        xmp = providerXmp,
                        fileMimeType = actualMimeType,
                        fileSizeBytes = actualSize,
                        readAt = { offset, count -> readAt(fileDescriptor, offset, count) },
                    )
                }
                val providerEvidence = providerInspection.evidence.copy(
                    providerXmpStatus = providerXmpResult?.status,
                    providerXmpReason = providerXmpResult?.reason,
                    providerXmpEvidence = providerXmpResult?.evidence,
                )
                val relatedFiles = relatedFileInspector.inspect(
                    treeUri = treeUri,
                    photo = photo,
                    cancellationSignal = cancellationSignal,
                    checkpoint = checkpoint,
                )
                val sefTrailer = SamsungSefTrailerParser.parse(
                    reader = reader,
                    fileSize = actualSize,
                    jpegEoiOffset = jpegScan.evidence.eoiOffset,
                    checkpoint = checkpoint,
                )
                val samsungInvestigation = SamsungMotionPhotoInvestigator.investigate(
                    mimeType = actualMimeType,
                    jpeg = jpegScan.evidence,
                    provider = providerEvidence,
                    relatedFiles = relatedFiles,
                    exifMake = exifMake,
                    exifModel = exifModel,
                    sefTrailer = sefTrailer,
                )
                val samsungResult = SamsungMotionPhotoDetector.detect(
                    mimeType = actualMimeType,
                    jpeg = jpegScan.evidence,
                    sefTrailer = sefTrailer,
                )
                val mergedResult = mergeMotionPhotoResults(standardResult, samsungResult)
                checkpoint()

                MotionPhotoDiagnostic(
                    documentUri = photo.documentUri,
                    displayName = currentDocument.displayName ?: photo.displayName,
                    mimeType = actualMimeType,
                    fileSizeBytes = actualSize,
                    exifMake = exifMake,
                    exifModel = exifModel,
                    exifSoftware = exifSoftware,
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
                        jpegScan.firstStandardXmp?.let { bytes ->
                            add(
                                MotionXmpSourceInfo(
                                    source = XMP_SOURCE_JPEG_APP1,
                                    sizeBytes = bytes.size,
                                    selectedForCurrentDetection = false,
                                )
                            )
                        }
                        providerInspection.providerXmp?.let { bytes ->
                            add(
                                MotionXmpSourceInfo(
                                    source = XMP_SOURCE_MEDIASTORE,
                                    sizeBytes = bytes.size,
                                    selectedForCurrentDetection = false,
                                )
                            )
                        }
                    },
                    currentStatus = mergedResult.status,
                    currentReason = mergedResult.reason,
                    currentEvidence = mergedResult.evidence,
                    alternateJpegApp1Status = alternateResult?.status,
                    alternateJpegApp1Reason = alternateResult?.reason,
                    alternateJpegApp1Evidence = alternateResult?.evidence,
                    boundedTailScanBytes = tailScan.scannedBytes,
                    tailIsobmffOffset = tailScan.ftypOffset,
                    exifInterfaceReadable = exifResult.isSuccess,
                    jpegStructure = jpegScan.evidence,
                    providerMetadata = providerEvidence,
                    relatedFiles = relatedFiles,
                    samsungInvestigation = samsungInvestigation,
                    notes = buildList {
                        if (exifXmp == null) {
                            add("ExifInterface.TAG_XMP は取得できませんでした。")
                        }
                        if (exifResult.isFailure) {
                            add("ExifInterface自体がこのFileDescriptorのmetadataを解析できませんでした。")
                        } else if (jpegScan.evidence.exifApp1Present && exifMake == null &&
                            exifModel == null && exifSoftware == null
                        ) {
                            add("Exif APP1/TIFFは存在しますが、ExifInterfaceのMake/Model/Softwareは空です。")
                        } else if (!jpegScan.evidence.exifApp1Present) {
                            add("JPEG構造上、Exif APP1/TIFF headerは見つかりませんでした。")
                        }
                        if (app1Xmp != null) {
                            add("ExifInterfaceの結果と異なる標準JPEG APP1 XMPを検出しました。")
                        }
                        if (jpegScan.evidence.extendedXmpApp1Present) {
                            add("JPEG Extended XMP markerを検出しましたが、結合解析は未対応です。")
                        }
                        if (jpegScan.evidence.standardXmpApp1Count > 1) {
                            add("標準JPEG APP1 XMPを複数検出しました。先頭候補だけを追加診断に使用しました。")
                        }
                        if (providerInspection.providerXmp != null) {
                            add("MediaStore公開XMPを診断しましたが、標準判定の自動上書きには使用していません。")
                        }
                        if (tailScan.ftypOffset != null) {
                            add("限定走査で構造上妥当なftyp box候補を検出しました。単独ではMotion判定に使用しません。")
                        }
                        if (tailScan.candidateLimitReached) {
                            add("ftyp候補数が診断上限に達したため、末尾走査を安全に打ち切りました。")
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
        } catch (exception: android.os.OperationCanceledException) {
            throw CancellationException("Motion Photo diagnosis was cancelled.", exception)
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
private const val XMP_SOURCE_MEDIASTORE = "MediaStore XMP column"
