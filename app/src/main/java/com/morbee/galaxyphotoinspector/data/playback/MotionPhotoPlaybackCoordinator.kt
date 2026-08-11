package com.morbee.galaxyphotoinspector.data.playback

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.media.MediaPlayer
import android.net.Uri
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.system.Os
import androidx.exifinterface.media.ExifInterface
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableContentResolverCall
import com.morbee.galaxyphotoinspector.data.metadata.DiagnosticRandomAccessReader
import com.morbee.galaxyphotoinspector.data.metadata.MotionPhotoDetector
import com.morbee.galaxyphotoinspector.data.metadata.MotionPhotoDiagnosticScanner
import com.morbee.galaxyphotoinspector.data.metadata.SamsungMotionPhotoDetector
import com.morbee.galaxyphotoinspector.data.metadata.SamsungSefTrailerParser
import com.morbee.galaxyphotoinspector.data.metadata.mergeMotionPhotoResults
import com.morbee.galaxyphotoinspector.data.metadata.readAt
import com.morbee.galaxyphotoinspector.data.saf.isSupportedLocalTreeUri
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

enum class MotionPlaybackPreparationResult {
    READY,
    STALE_OR_UNVERIFIABLE,
    UNSUPPORTED_SOURCE,
}

/**
 * The only component that gives a player access to the embedded Motion video byte range.
 * It opens the selected SAF document with mode "r", revalidates current identity and structure,
 * calls only MediaPlayer.setDataSource(fd, offset, length), and always closes the descriptor.
 */
class MotionPhotoPlaybackCoordinator(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val applicationContext = context.applicationContext
    private val resolver = applicationContext.contentResolver

    suspend fun configure(
        player: MediaPlayer,
        photo: PhotoMetadata,
        selectedTree: TreeReference,
    ): MotionPlaybackPreparationResult {
        val snapshot = photo.toMotionPlaybackSnapshot()
        if (snapshot.status != MotionPhotoStatus.MOTION) {
            return MotionPlaybackPreparationResult.STALE_OR_UNVERIFIABLE
        }
        return try {
            executeCancellableContentResolverCall<MotionPlaybackPreparationResult>(
                ioDispatcher.asExecutor()
            ) {
                    signal, isCancelled ->
                fun checkpoint() {
                    if (isCancelled()) throw CancellationException("Motion playback cancelled.")
                }
                val treeUri = Uri.parse(selectedTree.value)
                val documentUri = Uri.parse(snapshot.documentUri)
                if (!isExactSelectedDocument(treeUri, documentUri, snapshot.documentId)) {
                    return@executeCancellableContentResolverCall MotionPlaybackPreparationResult
                        .STALE_OR_UNVERIFIABLE
                }
                val before = queryCurrentDocument(documentUri, signal)
                    ?: return@executeCancellableContentResolverCall MotionPlaybackPreparationResult
                        .STALE_OR_UNVERIFIABLE
                checkpoint()
                val descriptor = resolver.openFileDescriptor(documentUri, "r", signal)
                    ?: return@executeCancellableContentResolverCall MotionPlaybackPreparationResult
                        .UNSUPPORTED_SOURCE
                descriptor.use { readOnlyDescriptor ->
                    val descriptorSize = runCatching {
                        Os.fstat(readOnlyDescriptor.fileDescriptor).st_size
                    }.getOrNull()?.takeIf { it > 0L }
                        ?: before.sizeBytes
                        ?: return@executeCancellableContentResolverCall MotionPlaybackPreparationResult
                            .UNSUPPORTED_SOURCE
                    val structure = verifyCurrentStructure(
                        photo = photo,
                        actualSize = descriptorSize,
                        fileDescriptor = readOnlyDescriptor.fileDescriptor,
                        checkpoint = ::checkpoint,
                    )
                    checkpoint()
                    val after = queryCurrentDocument(documentUri, signal)
                        ?: return@executeCancellableContentResolverCall MotionPlaybackPreparationResult
                            .STALE_OR_UNVERIFIABLE
                    val range = MotionPlaybackValidator.validate(
                        snapshot = snapshot,
                        before = before,
                        after = after,
                        descriptorSize = descriptorSize,
                        structure = structure,
                    ) ?: return@executeCancellableContentResolverCall MotionPlaybackPreparationResult
                        .STALE_OR_UNVERIFIABLE
                    checkpoint()
                    player.setDataSource(
                        readOnlyDescriptor.fileDescriptor,
                        range.offset,
                        range.length,
                    )
                    MotionPlaybackPreparationResult.READY
                }
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: OperationCanceledException) {
            throw CancellationException("Motion playback cancelled.")
        } catch (_: IOException) {
            MotionPlaybackPreparationResult.UNSUPPORTED_SOURCE
        } catch (_: Exception) {
            MotionPlaybackPreparationResult.STALE_OR_UNVERIFIABLE
        }
    }

    private fun verifyCurrentStructure(
        photo: PhotoMetadata,
        actualSize: Long,
        fileDescriptor: java.io.FileDescriptor,
        checkpoint: () -> Unit,
    ): VerifiedMotionStructure {
        val reader = DiagnosticRandomAccessReader { offset, count ->
            readAt(fileDescriptor, offset, count)
        }
        val exif = ExifInterface(fileDescriptor)
        val standard = MotionPhotoDetector.detect(
            xmp = exif.getAttributeBytes(ExifInterface.TAG_XMP),
            fileMimeType = photo.mimeType,
            fileSizeBytes = actualSize,
            readAt = reader::readAt,
            checkpoint = checkpoint,
        )
        checkpoint()
        val preliminarySef = SamsungSefTrailerParser.parse(
            reader = reader,
            fileSize = actualSize,
            jpegEoiOffset = null,
            checkpoint = checkpoint,
        )
        val samsung = if (photo.mimeType.equals("image/jpeg", ignoreCase = true)) {
            val envelope = MotionPhotoDiagnosticScanner.inspectTerminalJpegEnvelope(
                reader = reader,
                fileSize = actualSize,
                checkpoint = checkpoint,
            )
            val jpeg = if (envelope.scanComplete && !preliminarySef.seftPresent) {
                envelope
            } else {
                MotionPhotoDiagnosticScanner.inspectJpegStructure(
                    reader = reader,
                    fileSize = actualSize,
                    checkpoint = checkpoint,
                ).evidence
            }
            val verifiedSef = SamsungSefTrailerParser.parse(
                reader = reader,
                fileSize = actualSize,
                jpegEoiOffset = jpeg.eoiOffset,
                checkpoint = checkpoint,
            )
            SamsungMotionPhotoDetector.detect(photo.mimeType, jpeg, verifiedSef)
        } else {
            SamsungMotionPhotoDetector.detect(
                photo.mimeType,
                com.morbee.galaxyphotoinspector.domain.model.JpegStructureEvidence(),
                preliminarySef,
            )
        }
        val result = mergeMotionPhotoResults(standard, samsung)
        return VerifiedMotionStructure(
            status = result.status,
            videoOffset = result.estimatedStillBytes,
            videoLength = result.estimatedMotionBytes,
        )
    }

    private fun queryCurrentDocument(
        uri: Uri,
        signal: android.os.CancellationSignal,
    ): CurrentPlaybackDocument? = resolver.query(
        uri,
        CURRENT_DOCUMENT_PROJECTION,
        null,
        null,
        null,
        signal,
    )?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val value = CurrentPlaybackDocument(
            documentId = cursor.requiredString(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            displayName = cursor.requiredString(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            mimeType = cursor.requiredString(DocumentsContract.Document.COLUMN_MIME_TYPE),
            sizeBytes = cursor.optionalLong(DocumentsContract.Document.COLUMN_SIZE),
            lastModifiedMillis = cursor.optionalLong(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ),
        )
        if (cursor.moveToNext()) null else value
    }

    private fun isExactSelectedDocument(
        treeUri: Uri,
        documentUri: Uri,
        expectedDocumentId: String,
    ): Boolean = runCatching {
        isSupportedLocalTreeUri(treeUri) &&
            documentUri.scheme == ContentResolver.SCHEME_CONTENT &&
            documentUri.authority == treeUri.authority &&
            DocumentsContract.isDocumentUri(applicationContext, documentUri) &&
            DocumentsContract.getTreeDocumentId(documentUri) ==
            DocumentsContract.getTreeDocumentId(treeUri) &&
            DocumentsContract.getDocumentId(documentUri) == expectedDocumentId &&
            expectedDocumentId.isStrictDescendantOf(DocumentsContract.getTreeDocumentId(treeUri))
    }.getOrDefault(false)
}

private fun Cursor.requiredString(column: String): String =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) error("Missing required provider column.") else getString(index)
    }

private fun Cursor.optionalLong(column: String): Long? =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) null else getLong(index).takeIf { it >= 0L }
    }

private fun String.isStrictDescendantOf(root: String): Boolean =
    this != root && if (root.endsWith(':')) startsWith(root) else startsWith("$root/")

private val CURRENT_DOCUMENT_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
)
