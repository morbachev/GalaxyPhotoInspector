package com.morbee.galaxyphotoinspector.data.metadata

import android.content.ContentResolver
import android.net.Uri
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import com.morbee.galaxyphotoinspector.domain.analysis.DeviceOriginClassifier
import com.morbee.galaxyphotoinspector.domain.analysis.PhotoContentAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.FileAnalysisIssue
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableContentResolverCall
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

class AndroidPhotoContentAnalyzer(
    private val contentResolver: ContentResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoContentAnalyzer {
    override suspend fun analyze(
        photo: PhotoMetadata,
        currentDevice: DeviceIdentity,
    ): PhotoMetadata {
        if (!ExifInterface.isSupportedMimeType(photo.mimeType)) {
            return photo.copy(
                motionPhotoStatus = MotionPhotoStatus.UNKNOWN,
                motionPhotoReason = MotionPhotoReason.UNSUPPORTED_FORMAT,
                analysisIssue = FileAnalysisIssue.UNSUPPORTED,
            )
        }

        return executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
                cancellationSignal, isCancelled ->
            fun checkpoint() {
                if (isCancelled()) throw CancellationException("Photo analysis cancelled.")
            }
            val uri = Uri.parse(photo.documentUri)
            val fileDescriptor = contentResolver.openFileDescriptor(uri, "r", cancellationSignal)
                ?: throw IOException("The selected document could not be opened for reading.")
            fileDescriptor.use { parcelFileDescriptor ->
                val actualSize = runCatching { Os.fstat(parcelFileDescriptor.fileDescriptor).st_size }
                    .getOrNull()?.takeIf { it > 0L } ?: photo.sizeBytes
                val exif = ExifInterface(parcelFileDescriptor.fileDescriptor)
                checkpoint()
                val make = exif.attribute(ExifInterface.TAG_MAKE)
                val model = exif.attribute(ExifInterface.TAG_MODEL)
                val software = exif.attribute(ExifInterface.TAG_SOFTWARE)
                val xmp = exif.getAttributeBytes(ExifInterface.TAG_XMP)
                val standardResult = MotionPhotoDetector.detect(
                    xmp = xmp,
                    fileMimeType = photo.mimeType,
                    fileSizeBytes = actualSize,
                    readAt = { offset, count ->
                        readAt(parcelFileDescriptor.fileDescriptor, offset, count)
                    },
                    checkpoint = ::checkpoint,
                )
                checkpoint()
                val preliminarySef = SamsungSefTrailerParser.parse(
                    reader = DiagnosticRandomAccessReader { offset, count ->
                        readAt(parcelFileDescriptor.fileDescriptor, offset, count)
                    },
                    fileSize = actualSize,
                    jpegEoiOffset = null,
                    checkpoint = ::checkpoint,
                )
                val samsungResult = if (photo.mimeType.equals("image/jpeg", ignoreCase = true)) {
                    val reader = DiagnosticRandomAccessReader { offset, count ->
                        readAt(parcelFileDescriptor.fileDescriptor, offset, count)
                    }
                    val terminalEnvelope =
                        MotionPhotoDiagnosticScanner.inspectTerminalJpegEnvelope(
                            reader = reader,
                            fileSize = actualSize,
                            checkpoint = ::checkpoint,
                        )
                    val jpeg = if (
                        terminalEnvelope.scanComplete && !preliminarySef.seftPresent
                    ) {
                        terminalEnvelope
                    } else {
                        MotionPhotoDiagnosticScanner.inspectJpegStructure(
                            reader = reader,
                            fileSize = actualSize,
                            checkpoint = ::checkpoint,
                        ).evidence
                    }
                    val verifiedSef = SamsungSefTrailerParser.parse(
                        reader = DiagnosticRandomAccessReader { offset, count ->
                            readAt(parcelFileDescriptor.fileDescriptor, offset, count)
                        },
                        fileSize = actualSize,
                        jpegEoiOffset = jpeg.eoiOffset,
                        checkpoint = ::checkpoint,
                    )
                    SamsungMotionPhotoDetector.detect(photo.mimeType, jpeg, verifiedSef)
                } else {
                    SamsungMotionPhotoDetector.detect(
                        photo.mimeType,
                        com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence(),
                        preliminarySef,
                    )
                }
                val motionResult = mergeMotionPhotoResults(standardResult, samsungResult)
                photo.copy(
                    width = positiveAttribute(
                        exif,
                        ExifInterface.TAG_PIXEL_X_DIMENSION,
                        ExifInterface.TAG_IMAGE_WIDTH,
                    ),
                    height = positiveAttribute(
                        exif,
                        ExifInterface.TAG_PIXEL_Y_DIMENSION,
                        ExifInterface.TAG_IMAGE_LENGTH,
                    ),
                    exifMake = make,
                    exifModel = model,
                    exifSoftware = software,
                    capturedAt = exif.attribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                        ?: exif.attribute(ExifInterface.TAG_DATETIME),
                    deviceOrigin = DeviceOriginClassifier.classify(make, model, currentDevice),
                    motionPhotoStatus = motionResult.status,
                    motionPhotoReason = motionResult.reason,
                    estimatedStillBytes = motionResult.estimatedStillBytes,
                    estimatedMotionBytes = motionResult.estimatedMotionBytes,
                    analysisIssue = null,
                )
            }
        }
    }
}

private fun ExifInterface.attribute(tag: String): String? =
    getAttribute(tag)?.trim()?.takeIf(String::isNotEmpty)

private fun positiveAttribute(exif: ExifInterface, primary: String, fallback: String): Int? =
    exif.getAttributeInt(primary, 0).takeIf { it > 0 }
        ?: exif.getAttributeInt(fallback, 0).takeIf { it > 0 }

internal fun readAt(
    fileDescriptor: java.io.FileDescriptor,
    offset: Long,
    count: Int,
): ByteArray? = try {
    val buffer = ByteArray(count)
    val bytesRead = Os.pread(fileDescriptor, buffer, 0, buffer.size, offset)
    if (bytesRead <= 0) null else buffer.copyOf(bytesRead)
} catch (_: Exception) {
    null
}
