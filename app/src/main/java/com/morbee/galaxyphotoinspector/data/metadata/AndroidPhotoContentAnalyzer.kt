package com.morbee.galaxyphotoinspector.data.metadata

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import com.morbee.galaxyphotoinspector.domain.analysis.DeviceOriginClassifier
import com.morbee.galaxyphotoinspector.domain.analysis.PhotoContentAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.FileAnalysisIssue
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AndroidPhotoContentAnalyzer(
    private val contentResolver: ContentResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoContentAnalyzer {
    override suspend fun analyze(
        photo: PhotoMetadata,
        currentDevice: DeviceIdentity,
    ): PhotoMetadata = withContext(ioDispatcher) {
        currentCoroutineContext().ensureActive()
        if (!ExifInterface.isSupportedMimeType(photo.mimeType)) {
            return@withContext photo.copy(
                motionPhotoStatus = MotionPhotoStatus.UNKNOWN,
                motionPhotoReason = MotionPhotoReason.UNSUPPORTED_FORMAT,
                analysisIssue = FileAnalysisIssue.UNSUPPORTED,
            )
        }

        val cancellationSignal = CancellationSignal()
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) cancellationSignal.cancel()
        }
        try {
            val uri = Uri.parse(photo.documentUri)
            val fileDescriptor = contentResolver.openFileDescriptor(uri, "r", cancellationSignal)
                ?: throw IOException("The selected document could not be opened for reading.")
            fileDescriptor.use { parcelFileDescriptor ->
                val exif = ExifInterface(parcelFileDescriptor.fileDescriptor)
                currentCoroutineContext().ensureActive()
                val make = exif.attribute(ExifInterface.TAG_MAKE)
                val model = exif.attribute(ExifInterface.TAG_MODEL)
                val software = exif.attribute(ExifInterface.TAG_SOFTWARE)
                val xmp = exif.getAttributeBytes(ExifInterface.TAG_XMP)
                val motionResult = MotionPhotoDetector.detect(
                    xmp = xmp,
                    fileMimeType = photo.mimeType,
                    fileSizeBytes = photo.sizeBytes,
                    readAt = { offset, count ->
                        readAt(parcelFileDescriptor.fileDescriptor, offset, count)
                    },
                )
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
        } finally {
            cancellationHandle?.dispose()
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
