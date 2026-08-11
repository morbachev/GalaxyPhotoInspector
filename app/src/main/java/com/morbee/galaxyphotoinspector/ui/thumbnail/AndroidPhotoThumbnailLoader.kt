package com.morbee.galaxyphotoinspector.ui.thumbnail

import android.content.ComponentCallbacks2
import android.content.ContentResolver
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.DocumentsContract
import android.util.Size
import androidx.core.graphics.scale
import androidx.core.net.toUri
import com.morbee.galaxyphotoinspector.data.saf.isSupportedLocalTreeUri
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableContentResolverCall
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.util.concurrent.atomic.AtomicBoolean

/** Local SAF-only thumbnail loader. It never opens a writable descriptor or persists pixels. */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class AndroidPhotoThumbnailLoader(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoThumbnailLoader, ComponentCallbacks2 {
    private val applicationContext = context.applicationContext
    private val resolver = applicationContext.contentResolver
    private val gridCache = BoundedLruCache<ThumbnailCacheKey, Bitmap>(
        maximumWeight = THUMBNAIL_MEMORY_CACHE_BYTES,
        weigh = { bitmap -> bitmap.allocationByteCount.toLong() },
    )
    private val previewCache = BoundedLruCache<ThumbnailCacheKey, Bitmap>(
        maximumWeight = PREVIEW_MEMORY_CACHE_BYTES,
        weigh = { bitmap -> bitmap.allocationByteCount.toLong() },
    )
    private val source = AndroidThumbnailSource(resolver, ioDispatcher)
    private val gridCoordinator = ThumbnailLoadCoordinator(
        source = source,
        cache = gridCache,
    )
    private val previewCoordinator = ThumbnailLoadCoordinator(
        source = source,
        cache = previewCache,
    )
    private val closed = AtomicBoolean(false)

    init {
        applicationContext.registerComponentCallbacks(this)
    }

    override suspend fun load(request: PhotoThumbnailRequest): ThumbnailResult<Bitmap> = when (
        request.purpose
    ) {
        ThumbnailPurpose.GRID -> gridCoordinator.load(request)
        ThumbnailPurpose.PREVIEW,
        ThumbnailPurpose.ZOOM,
        -> previewCoordinator.load(request)
    }

    override fun clearMemory() {
        gridCoordinator.clearMemory()
        previewCoordinator.clearMemory()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        applicationContext.unregisterComponentCallbacks(this)
        source.close()
        clearMemory()
    }

    override fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            clearMemory()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            gridCoordinator.trimMemory(THUMBNAIL_MEMORY_CACHE_BYTES / 2L)
            previewCoordinator.trimMemory(PREVIEW_MEMORY_CACHE_BYTES / 2L)
        }
    }

    override fun onLowMemory() = clearMemory()

    override fun onConfigurationChanged(newConfig: Configuration) = Unit
}

private class AndroidThumbnailSource(
    private val resolver: ContentResolver,
    private val ioDispatcher: CoroutineDispatcher,
) : ThumbnailSource<Bitmap> {
    private val requests = PendingRequestRegistry<CancellationSignal>(CancellationSignal::cancel)

    override suspend fun load(
        request: PhotoThumbnailRequest,
    ): ThumbnailSourceResult<Bitmap> {
        val identity = request.identity
        val treeUri = identity.selectedTreeUri.toUri()
        val documentUri = identity.documentUri.toUri()
        if (!isExactSelectedDocument(treeUri, documentUri, identity)) {
            return ThumbnailSourceResult.Failed(ThumbnailFailureReason.INVALID_SCOPE)
        }
        val signal = CancellationSignal()
        if (!requests.register(signal)) {
            return ThumbnailSourceResult.Failed(ThumbnailFailureReason.UNAVAILABLE)
        }
        return try {
            executeCancellableContentResolverCall(
                executor = ioDispatcher.asExecutor(),
                signal = signal,
            ) { cancellationSignal, isCancelled ->
                if (isCancelled()) throw CancellationException("Thumbnail request cancelled.")
                val current = queryCurrentDocument(documentUri, cancellationSignal)
                    ?: return@executeCancellableContentResolverCall ThumbnailSourceResult.Failed(
                        ThumbnailFailureReason.MISSING
                    )
                if (!current.matches(identity)) {
                    return@executeCancellableContentResolverCall ThumbnailSourceResult.Failed(
                        ThumbnailFailureReason.STALE_SOURCE
                    )
                }
                if (isCancelled()) throw CancellationException("Thumbnail request cancelled.")
                val bitmap = resolver.loadThumbnail(
                    documentUri,
                    Size(request.requestedSize.width, request.requestedSize.height),
                    cancellationSignal,
                )
                val bounded = bitmap.boundedTo(request.requestedSize)
                    ?: return@executeCancellableContentResolverCall ThumbnailSourceResult.Failed(
                        ThumbnailFailureReason.UNAVAILABLE
                    )
                ThumbnailSourceResult.Loaded(bounded)
            }
        } catch (exception: OperationCanceledException) {
            throw CancellationException("Thumbnail request cancelled.", exception)
        } catch (_: FileNotFoundException) {
            ThumbnailSourceResult.Failed(ThumbnailFailureReason.MISSING)
        } catch (_: SecurityException) {
            ThumbnailSourceResult.Failed(ThumbnailFailureReason.ACCESS_DENIED)
        } catch (_: UnsupportedOperationException) {
            ThumbnailSourceResult.Failed(ThumbnailFailureReason.UNSUPPORTED)
        } catch (_: IOException) {
            ThumbnailSourceResult.Failed(ThumbnailFailureReason.UNAVAILABLE)
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            ThumbnailSourceResult.Failed(ThumbnailFailureReason.UNAVAILABLE)
        } finally {
            requests.unregister(signal)
        }
    }

    fun close() = requests.close()

    private fun queryCurrentDocument(
        uri: Uri,
        signal: CancellationSignal,
    ): CurrentThumbnailDocument? = resolver.query(
        uri,
        CURRENT_DOCUMENT_PROJECTION,
        null,
        null,
        null,
        signal,
    )?.use { cursor ->
        if (!cursor.moveToFirst()) return@use null
        val documentIdIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
        val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
        if (documentIdIndex < 0 || mimeIndex < 0 || cursor.isNull(documentIdIndex) ||
            cursor.isNull(mimeIndex)
        ) return@use null
        val result = CurrentThumbnailDocument(
            documentId = cursor.getString(documentIdIndex),
            mimeType = cursor.getString(mimeIndex),
            sizeBytes = cursor.optionalLong(DocumentsContract.Document.COLUMN_SIZE),
            lastModifiedMillis = cursor.optionalLong(
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            ),
        )
        if (cursor.moveToNext()) null else result
    }
}

private data class CurrentThumbnailDocument(
    val documentId: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
) {
    fun matches(identity: PhotoThumbnailIdentity): Boolean =
        documentId == identity.documentId &&
            mimeType == identity.mimeType &&
            sizeBytes == identity.sizeBytes &&
            lastModifiedMillis == identity.lastModifiedMillis
}

private fun isExactSelectedDocument(
    treeUri: Uri,
    documentUri: Uri,
    identity: PhotoThumbnailIdentity,
): Boolean = runCatching {
    isSupportedLocalTreeUri(treeUri) &&
        documentUri.scheme == "content" &&
        documentUri.authority == treeUri.authority &&
        DocumentsContract.getTreeDocumentId(treeUri) == identity.selectedTreeDocumentId &&
        DocumentsContract.getTreeDocumentId(documentUri) == identity.selectedTreeDocumentId &&
        DocumentsContract.getDocumentId(documentUri) == identity.documentId
}.getOrDefault(false)

private fun Bitmap.boundedTo(size: ThumbnailPixelSize): Bitmap? {
    if (width <= 0 || height <= 0) return null
    val scale = minOf(
        1f,
        size.width.toFloat() / width.toFloat(),
        size.height.toFloat() / height.toFloat(),
    )
    if (scale >= 1f) return this
    val targetWidth = (width * scale).toInt().coerceAtLeast(1)
    val targetHeight = (height * scale).toInt().coerceAtLeast(1)
    return scale(targetWidth, targetHeight)
}

private fun android.database.Cursor.optionalLong(column: String): Long? {
    val index = getColumnIndex(column)
    return if (index < 0 || isNull(index)) null else getLong(index)
}

private val CURRENT_DOCUMENT_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
)
