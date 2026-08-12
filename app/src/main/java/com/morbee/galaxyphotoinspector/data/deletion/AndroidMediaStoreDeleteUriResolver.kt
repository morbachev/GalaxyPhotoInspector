package com.morbee.galaxyphotoinspector.data.deletion

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableContentResolverCall
import com.morbee.galaxyphotoinspector.data.saf.isSupportedLocalTreeUri
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.asExecutor

/** Android provider adapter for the isolated, provider-independent delete URI resolver. */
internal class AndroidMediaStoreDeleteUriGateway(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher,
) : MediaStoreDeleteUriGateway {
    private val applicationContext = context.applicationContext
    private val resolver = applicationContext.contentResolver

    override suspend fun readCurrentDocument(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): DocumentLookup = try {
        currentCoroutineContext().ensureActive()
        val treeUri = Uri.parse(selectedTreeUri)
        val documentUri = Uri.parse(snapshot.documentUri)
        if (!isSupportedLocalTreeUri(treeUri) ||
            documentUri.scheme != ContentResolver.SCHEME_CONTENT ||
            documentUri.authority != treeUri.authority ||
            !DocumentsContract.isDocumentUri(applicationContext, documentUri)
        ) return DocumentLookup.Unsupported
        val treeId = DocumentsContract.getTreeDocumentId(treeUri)
        val embeddedTreeId = DocumentsContract.getTreeDocumentId(documentUri)
        val currentId = DocumentsContract.getDocumentId(documentUri)
        if (treeId != embeddedTreeId || currentId != snapshot.documentId ||
            !currentId.isStrictDescendantOf(treeId)
        ) return DocumentLookup.Unsupported
        val volume = currentId.mediaStoreVolumeName() ?: return DocumentLookup.Unsupported
        val relativePath = currentId.mediaRelativePath() ?: return DocumentLookup.Unsupported
        val row = queryDocument(documentUri) ?: return DocumentLookup.NotFound
        if (!snapshot.matchesDocument(row)) return DocumentLookup.Stale
        DocumentLookup.Found(
            CurrentDocumentRecord(
                documentId = row.documentId,
                documentUri = documentUri.toString(),
                displayName = row.displayName,
                mimeType = row.mimeType,
                sizeBytes = requireNotNull(row.sizeBytes),
                lastModifiedMillis = requireNotNull(row.lastModifiedMillis),
                volumeName = volume,
                mediaRelativePath = relativePath,
            )
        )
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: SecurityException) {
        DocumentLookup.ProviderError
    } catch (_: Exception) {
        DocumentLookup.ProviderError
    }

    override suspend fun directRows(document: CurrentDocumentRecord): MediaRowsLookup = try {
        currentCoroutineContext().ensureActive()
        val documentUri = Uri.parse(document.documentUri)
        // ExternalStorageProvider commonly returns a tree-scoped document URI. Samsung's
        // provider may not map that URI shape even though the canonical document URI for the
        // same exact document ID is supported by the platform mapping API. Keep the tree URI for
        // all source reads, but canonicalize only the platform mapping input.
        val canonicalDocumentUri = DocumentsContract.buildDocumentUri(
            requireNotNull(documentUri.authority),
            document.documentId,
        )
        var mappingProviderError = false
        val mediaUri = listOf(canonicalDocumentUri, documentUri)
            .distinct()
            .firstNotNullOfOrNull { candidate ->
                try {
                    MediaStore.getMediaUri(applicationContext, candidate)
                } catch (_: Exception) {
                    mappingProviderError = true
                    null
                }
            }
            ?: return if (mappingProviderError) {
                MediaRowsLookup.ProviderError
            } else {
                MediaRowsLookup.NotAvailable
            }
        if (mediaUri.scheme != ContentResolver.SCHEME_CONTENT ||
            mediaUri.authority != MediaStore.AUTHORITY
        ) return MediaRowsLookup.NotAvailable
        val rows = queryMediaRows(mediaUri, null, null)
        if (rows.isEmpty()) MediaRowsLookup.NotAvailable else MediaRowsLookup.Found(rows)
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        MediaRowsLookup.ProviderError
    }

    override suspend fun compoundRows(document: CurrentDocumentRecord): MediaRowsLookup = try {
        currentCoroutineContext().ensureActive()
        val collection = MediaStore.Images.Media.getContentUri(document.volumeName)
        val rows = queryMediaRows(
            uri = collection,
            selection = COMPOUND_SELECTION,
            selectionArgs = arrayOf(
                document.displayName,
                document.sizeBytes.toString(),
                document.mimeType,
                document.mediaRelativePath.normalizedMediaRelativePath(),
                (document.lastModifiedMillis / 1_000L).toString(),
            ),
        )
        if (rows.isEmpty()) MediaRowsLookup.NotAvailable else MediaRowsLookup.Found(rows)
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        MediaRowsLookup.ProviderError
    }

    override suspend fun sha256(documentUri: String): String? = try {
        currentCoroutineContext().ensureActive()
        val descriptor = executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
                signal, isCancelled ->
            if (isCancelled()) throw CancellationException("Source digest cancelled.")
            resolver.openFileDescriptor(Uri.parse(documentUri), "r", signal)
        } ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val buffer = ByteArray(DIGEST_BUFFER_BYTES)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    private suspend fun queryDocument(uri: Uri): DocumentRow? =
        executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
                signal, isCancelled ->
            if (isCancelled()) throw CancellationException("Document query cancelled.")
            resolver.query(uri, DOCUMENT_PROJECTION, null, null, null, signal)?.use { cursor ->
                if (isCancelled()) throw CancellationException("Document query cancelled.")
                if (!cursor.moveToFirst()) return@use null
                val row = DocumentRow(
                    documentId = cursor.requiredString(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID
                    ),
                    displayName = cursor.requiredString(
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    ),
                    mimeType = cursor.requiredString(DocumentsContract.Document.COLUMN_MIME_TYPE),
                    sizeBytes = cursor.nullableLong(DocumentsContract.Document.COLUMN_SIZE),
                    lastModifiedMillis = cursor.nullableLong(
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED
                    ),
                )
                if (cursor.moveToNext()) null else row
            }
        }

    private suspend fun queryMediaRows(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
    ): List<MediaStoreRow> = executeCancellableContentResolverCall(ioDispatcher.asExecutor()) {
            signal, isCancelled ->
        if (isCancelled()) throw CancellationException("MediaStore query cancelled.")
        resolver.query(
            uri,
            MEDIA_PROJECTION,
            selection,
            selectionArgs,
            "${BaseColumns._ID} ASC",
            signal,
        )?.use { cursor ->
            val rows = ArrayList<MediaStoreRow>(2)
            while (cursor.moveToNext() && rows.size < MAX_MEDIASTORE_CANDIDATES) {
                if (isCancelled()) throw CancellationException("MediaStore query cancelled.")
                val id = cursor.requiredLong(BaseColumns._ID)
                val volume = cursor.requiredString(MediaStore.MediaColumns.VOLUME_NAME)
                val mediaUri = ContentUris.withAppendedId(
                    MediaStore.Images.Media.getContentUri(volume),
                    id,
                )
                rows += MediaStoreRow(
                    mediaUri = mediaUri.toString(),
                    id = id,
                    volumeName = volume,
                    displayName = cursor.requiredString(MediaStore.MediaColumns.DISPLAY_NAME),
                    relativePath = cursor.requiredString(MediaStore.MediaColumns.RELATIVE_PATH),
                    mimeType = cursor.requiredString(MediaStore.MediaColumns.MIME_TYPE),
                    sizeBytes = cursor.requiredLong(MediaStore.MediaColumns.SIZE),
                    dateModifiedSeconds = cursor.requiredLong(
                        MediaStore.MediaColumns.DATE_MODIFIED
                    ),
                    width = cursor.nullableInt(MediaStore.MediaColumns.WIDTH),
                    height = cursor.nullableInt(MediaStore.MediaColumns.HEIGHT),
                    generationModified = cursor.nullableLong(
                        MediaStore.MediaColumns.GENERATION_MODIFIED
                    ),
                )
            }
            rows
        } ?: emptyList()
    }
}

private data class DocumentRow(
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
)

private fun DeletionPhotoSnapshot.matchesDocument(row: DocumentRow): Boolean =
    documentId == row.documentId &&
        displayName == row.displayName &&
        mimeType.equals(row.mimeType, ignoreCase = true) &&
        sizeBytes != null && sizeBytes >= 0L && sizeBytes == row.sizeBytes &&
        lastModifiedMillis != null && lastModifiedMillis > 0L &&
        lastModifiedMillis == row.lastModifiedMillis

private fun String.mediaStoreVolumeName(): String? {
    val separator = indexOf(':')
    if (separator <= 0) return null
    val storageVolume = substring(0, separator)
    return if (storageVolume.equals("primary", ignoreCase = true)) {
        MediaStore.VOLUME_EXTERNAL_PRIMARY
    } else {
        storageVolume.lowercase(Locale.ROOT)
    }
}

private fun String.mediaRelativePath(): String? {
    val separator = indexOf(':')
    if (separator <= 0) return null
    val path = substring(separator + 1).trim('/')
    if (path.isEmpty() || path.contains("../") || path.startsWith("..")) return null
    val slash = path.lastIndexOf('/')
    return if (slash < 0) "" else path.substring(0, slash + 1)
}

private fun String.normalizedMediaRelativePath(): String = trim('/').let { path ->
    if (path.isEmpty()) "" else "$path/"
}

private fun String.isStrictDescendantOf(root: String): Boolean =
    this != root && if (root.endsWith(':')) startsWith(root) else startsWith("$root/")

private fun Cursor.requiredString(column: String): String =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) error("Missing required provider column.") else getString(index)
    }

private fun Cursor.requiredLong(column: String): Long =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) error("Missing required provider column.") else getLong(index)
    }

private fun Cursor.nullableLong(column: String): Long? =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) null else getLong(index).takeIf { it >= 0L }
    }

private fun Cursor.nullableInt(column: String): Int? =
    getColumnIndexOrThrow(column).let { index ->
        if (isNull(index)) null else getInt(index).takeIf { it > 0 }
    }

private val DOCUMENT_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
)

private val MEDIA_PROJECTION = arrayOf(
    BaseColumns._ID,
    MediaStore.MediaColumns.VOLUME_NAME,
    MediaStore.MediaColumns.DISPLAY_NAME,
    MediaStore.MediaColumns.RELATIVE_PATH,
    MediaStore.MediaColumns.MIME_TYPE,
    MediaStore.MediaColumns.SIZE,
    MediaStore.MediaColumns.DATE_MODIFIED,
    MediaStore.MediaColumns.WIDTH,
    MediaStore.MediaColumns.HEIGHT,
    MediaStore.MediaColumns.GENERATION_MODIFIED,
)

private const val COMPOUND_SELECTION =
    "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
        "${MediaStore.MediaColumns.SIZE}=? AND " +
        "${MediaStore.MediaColumns.MIME_TYPE}=? AND " +
        "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
        "${MediaStore.MediaColumns.DATE_MODIFIED}=?"

private const val MAX_MEDIASTORE_CANDIDATES = 3
private const val DIGEST_BUFFER_BYTES = 256 * 1024
