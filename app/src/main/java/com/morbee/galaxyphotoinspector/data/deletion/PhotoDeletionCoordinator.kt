package com.morbee.galaxyphotoinspector.data.deletion

import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.database.Cursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.morbee.galaxyphotoinspector.data.saf.isSupportedLocalTreeUri
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableContentResolverCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withContext

/**
 * The only production component allowed to create an OS-confirmed photo deletion request.
 * It never deletes a document directly and never falls back to a SAF write operation.
 */
class PhotoDeletionCoordinator(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoDeletionPreparer {
    private val applicationContext = context.applicationContext
    private val validator = PhotoDeletionTransactionValidator(
        AndroidCurrentPhotoIdentitySource(applicationContext, ioDispatcher),
    )

    override suspend fun prepare(
        selection: DeletionSelectionSnapshot,
    ): DeletionPreparationResult = withContext(ioDispatcher) {
        require(selection.photos.isNotEmpty()) {
            "At least one explicitly selected photo is required."
        }
        if (selection.photos.size > MAX_DELETE_REQUEST_ITEMS) {
            throw TooManyPhotosSelectedException(MAX_DELETE_REQUEST_ITEMS)
        }
        validator.prepare(selection)
    }

    /** Repeats the full provider check immediately before an OS request may be created. */
    suspend fun finalize(
        prepared: PreparedPhotoDeletion,
    ): DeletionFinalizationResult = withContext(ioDispatcher) {
        validator.finalize(prepared)
    }

    fun createDeleteIntentSender(
        finalized: FinalizedPhotoDeletion,
        authorization: DeletionRequestAuthorization,
    ): IntentSender {
        val selection = finalized.selection
        require(selection.token == authorization.token) { "Deletion token changed." }
        require(selection.selectionGeneration == authorization.selectionGeneration) {
            "Deletion selection generation changed."
        }
        require(finalized.mediaUris == authorization.mediaUris) {
            "Authorized URI set differs from the revalidated URI set."
        }
        require(finalized.mediaUris.size == selection.photos.size) {
            "Partial deletion requests are forbidden."
        }
        require(finalized.mediaUris.size in 1..MAX_DELETE_REQUEST_ITEMS) {
            "The request must contain 1..$MAX_DELETE_REQUEST_ITEMS media items."
        }
        val mediaUris = finalized.mediaUris.map { value ->
            Uri.parse(value).also { uri ->
                require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                require(uri.authority == MediaStore.AUTHORITY)
            }
        }
        return MediaStore.createDeleteRequest(
            applicationContext.contentResolver,
            mediaUris,
        ).intentSender
    }
}

private class AndroidCurrentPhotoIdentitySource(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher,
) : CurrentPhotoIdentitySource {
    private val applicationContext = context.applicationContext
    private val contentResolver = applicationContext.contentResolver

    override suspend fun readCurrent(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): CurrentPhotoIdentity? = try {
        currentCoroutineContext().ensureActive()
        val treeUri = Uri.parse(selectedTreeUri)
        val documentUri = Uri.parse(snapshot.documentUri)
        if (!isDocumentInsideSelectedTree(treeUri, documentUri, snapshot.documentId)) return null

        val before = queryDocument(documentUri) ?: return null
        if (!snapshot.matchesDocument(before)) return null

        val mediaUri = MediaStore.getMediaUri(applicationContext, documentUri) ?: return null
        val mediaIdentity = mediaUri.toMediaStoreIdentity() ?: return null
        val mediaRow = queryMedia(mediaUri) ?: return null
        if (!mediaRow.matches(before, mediaIdentity.id)) return null

        // Detect a replacement that races the first provider query and MediaStore conversion.
        val after = queryDocument(documentUri) ?: return null
        if (before != after || !snapshot.matchesDocument(after)) return null
        currentCoroutineContext().ensureActive()

        CurrentPhotoIdentity(
            documentId = after.documentId,
            documentUri = documentUri.toString(),
            displayName = after.displayName,
            mimeType = after.mimeType,
            sizeBytes = after.sizeBytes,
            lastModifiedMillis = after.lastModifiedMillis,
            mediaUri = mediaUri.toString(),
            mediaStoreVolume = mediaIdentity.volume,
            mediaStoreId = mediaIdentity.id,
        )
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    private fun isDocumentInsideSelectedTree(
        treeUri: Uri,
        documentUri: Uri,
        expectedDocumentId: String,
    ): Boolean {
        if (!isSupportedLocalTreeUri(treeUri)) return false
        if (documentUri.scheme != ContentResolver.SCHEME_CONTENT) return false
        if (documentUri.authority != treeUri.authority) return false
        if (!DocumentsContract.isDocumentUri(applicationContext, documentUri)) return false
        if (documentUri.toString().isBlank()) return false
        return runCatching {
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val embeddedTreeDocumentId = DocumentsContract.getTreeDocumentId(documentUri)
            val currentDocumentId = DocumentsContract.getDocumentId(documentUri)
            embeddedTreeDocumentId == treeDocumentId &&
                currentDocumentId == expectedDocumentId &&
                currentDocumentId.isStrictDescendantOf(treeDocumentId)
        }.getOrDefault(false)
    }

    private suspend fun queryDocument(uri: Uri): DocumentRow? = querySingle(
        uri = uri,
        projection = DOCUMENT_PROJECTION,
    ) { cursor ->
        DocumentRow(
            documentId = cursor.requiredString(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            displayName = cursor.requiredString(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            mimeType = cursor.requiredString(DocumentsContract.Document.COLUMN_MIME_TYPE),
            sizeBytes = cursor.nullableLong(DocumentsContract.Document.COLUMN_SIZE),
            lastModifiedMillis = cursor.nullableLong(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ),
        )
    }

    private suspend fun queryMedia(uri: Uri): MediaRow? = querySingle(
        uri = uri,
        projection = MEDIA_PROJECTION,
    ) { cursor ->
        MediaRow(
            id = cursor.nullableLong(BaseColumns._ID),
            displayName = cursor.requiredString(OpenableColumns.DISPLAY_NAME),
            mimeType = cursor.requiredString(MEDIA_MIME_TYPE_COLUMN),
            sizeBytes = cursor.nullableLong(OpenableColumns.SIZE),
        )
    }

    private suspend fun <T> querySingle(
        uri: Uri,
        projection: Array<String>,
        read: (Cursor) -> T,
    ): T? {
        return executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
                cancellationSignal, isCancelled ->
            if (isCancelled()) throw CancellationException("Deletion validation cancelled.")
            contentResolver.query(
                uri,
                projection,
                null,
                null,
                null,
                cancellationSignal,
            )?.use { cursor ->
                if (isCancelled()) throw CancellationException("Deletion validation cancelled.")
                if (!cursor.moveToFirst()) return@use null
                val value = read(cursor)
                if (cursor.moveToNext()) null else value
            }
        }
    }
}

private data class DocumentRow(
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
)

private data class MediaRow(
    val id: Long?,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
) {
    fun matches(document: DocumentRow, expectedId: Long): Boolean =
        id == expectedId &&
            displayName == document.displayName &&
            mimeType == document.mimeType &&
            sizeBytes != null &&
            sizeBytes == document.sizeBytes
}

private data class MediaStoreIdentity(
    val volume: String,
    val id: Long,
)

private fun DeletionPhotoSnapshot.matchesDocument(current: DocumentRow): Boolean =
    documentId == current.documentId &&
        displayName == current.displayName &&
        mimeType == current.mimeType &&
        sizeBytes != null &&
        sizeBytes == current.sizeBytes &&
        lastModifiedMillis != null &&
        lastModifiedMillis > 0L &&
        lastModifiedMillis == current.lastModifiedMillis

private fun Uri.toMediaStoreIdentity(): MediaStoreIdentity? {
    if (scheme != ContentResolver.SCHEME_CONTENT || authority != MediaStore.AUTHORITY) return null
    val volume = pathSegments.firstOrNull()?.takeIf(String::isNotBlank) ?: return null
    val id = pathSegments.lastOrNull()?.toLongOrNull()?.takeIf { it >= 0L } ?: return null
    return MediaStoreIdentity(volume, id)
}

private fun String.isStrictDescendantOf(rootDocumentId: String): Boolean =
    this != rootDocumentId && if (rootDocumentId.endsWith(':')) {
        startsWith(rootDocumentId)
    } else {
        startsWith("$rootDocumentId/")
    }

private fun Cursor.requiredString(column: String): String =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) error("Missing required provider column.") else getString(index)
    }

private fun Cursor.nullableLong(column: String): Long? =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) null else getLong(index).takeIf { it >= 0L }
    }

class TooManyPhotosSelectedException(val maximum: Int) : IllegalArgumentException()

const val MAX_DELETE_REQUEST_ITEMS = 2_000

private val DOCUMENT_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
)

private val MEDIA_PROJECTION = arrayOf(
    BaseColumns._ID,
    OpenableColumns.DISPLAY_NAME,
    MEDIA_MIME_TYPE_COLUMN,
    OpenableColumns.SIZE,
)

private const val MEDIA_MIME_TYPE_COLUMN = "mime_type"
