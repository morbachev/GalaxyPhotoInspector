package com.morbee.galaxyphotoinspector.data.mediastore

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.MediaStore
import com.morbee.galaxyphotoinspector.data.concurrency.CancellableBlockingCall
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableBlocking
import com.morbee.galaxyphotoinspector.domain.model.PhotoSummary
import com.morbee.galaxyphotoinspector.domain.repository.PhotoRepository
import java.io.Closeable
import java.util.concurrent.Executor
import java.util.concurrent.locks.ReentrantLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

class MediaStorePhotoRepository internal constructor(
    private val queryFactory: () -> CancellableBlockingCall<List<PhotoSummary>>,
    private val queryExecutor: Executor,
) : PhotoRepository {
    private val queryLock = ReentrantLock()

    constructor(contentResolver: ContentResolver) : this(
        queryFactory = { MediaStorePhotoQuery(contentResolver) },
        queryExecutor = Dispatchers.IO.asExecutor(),
    )

    override suspend fun getPhotos(): List<PhotoSummary> =
        executeCancellableBlocking(
            call = SerializedBlockingCall(queryFactory(), queryLock),
            executor = queryExecutor,
        )
}

private class SerializedBlockingCall<T>(
    private val delegate: CancellableBlockingCall<T>,
    private val lock: ReentrantLock,
) : CancellableBlockingCall<T> {
    override fun execute(isCancelled: () -> Boolean): T {
        lock.lock()
        return try {
            if (isCancelled()) throw CancellationException("MediaStore query was cancelled.")
            delegate.execute(isCancelled)
        } finally {
            lock.unlock()
        }
    }

    override fun cancel() {
        delegate.cancel()
    }
}

private class MediaStorePhotoQuery(
    private val contentResolver: ContentResolver,
) : CancellableBlockingCall<List<PhotoSummary>> {
    private val cancellationSignal = CancellationSignal()

    override fun execute(isCancelled: () -> Boolean): List<PhotoSummary> {
        throwIfCancelled(isCancelled)

        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.RELATIVE_PATH,
        )
        val sortOrder = buildString {
            append(MediaStore.Images.Media.DATE_TAKEN)
            append(" DESC, ")
            append(MediaStore.Images.Media.DATE_ADDED)
            append(" DESC")
        }
        val cursor = contentResolver.query(
            collection,
            projection,
            null,
            null,
            sortOrder,
            cancellationSignal,
        ) ?: throw MediaStoreQueryUnavailableException()

        return readAllRows(
            cursor = cursor.asPhotoCursor(collection),
            checkCancellation = { throwIfCancelled(isCancelled) },
        )
    }

    override fun cancel() {
        cancellationSignal.cancel()
    }
}

internal interface RowCursor<out T> : Closeable {
    val count: Int

    fun moveToNext(): Boolean

    fun readCurrent(): T
}

internal class MediaStoreQueryUnavailableException :
    IllegalStateException("MediaStore query did not return a cursor.")

internal fun <T> readAllRows(
    cursor: RowCursor<T>?,
    checkCancellation: () -> Unit = {},
): List<T> {
    val availableCursor = cursor ?: throw MediaStoreQueryUnavailableException()
    return availableCursor.use {
        val rows = ArrayList<T>(availableCursor.count.coerceIn(0, MAX_PREALLOCATED_ROWS))
        while (true) {
            checkCancellation()
            if (!availableCursor.moveToNext()) break
            checkCancellation()
            rows.add(availableCursor.readCurrent())
        }
        rows
    }
}

private class MediaStorePhotoCursor(
    private val cursor: Cursor,
    private val collection: Uri,
) : RowCursor<PhotoSummary> {
    private val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
    private val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
    private val mimeTypeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
    private val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
    private val widthColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
    private val heightColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
    private val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
    private val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
    private val relativePathColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)

    override val count: Int
        get() = cursor.count

    override fun moveToNext(): Boolean = cursor.moveToNext()

    override fun readCurrent(): PhotoSummary {
        val id = cursor.getLong(idColumn)
        val dateTakenMillis = cursor.getNullableLong(dateTakenColumn)
            ?: cursor.getNullableLong(dateAddedColumn)?.times(1_000L)
        return PhotoSummary(
            id = id,
            uri = ContentUris.withAppendedId(collection, id),
            displayName = cursor.getString(nameColumn).orEmpty(),
            mimeType = cursor.getString(mimeTypeColumn),
            sizeBytes = cursor.getNullableLong(sizeColumn),
            width = cursor.getNullableInt(widthColumn),
            height = cursor.getNullableInt(heightColumn),
            dateTakenMillis = dateTakenMillis,
            relativePath = cursor.getString(relativePathColumn),
        )
    }

    override fun close() {
        cursor.close()
    }
}

private fun Cursor.asPhotoCursor(collection: Uri): RowCursor<PhotoSummary> = try {
    MediaStorePhotoCursor(this, collection)
} catch (throwable: Throwable) {
    close()
    throw throwable
}

private fun throwIfCancelled(isCancelled: () -> Boolean) {
    if (isCancelled()) throw CancellationException("MediaStore query was cancelled.")
}

private fun Cursor.getNullableLong(columnIndex: Int): Long? =
    if (isNull(columnIndex)) null else getLong(columnIndex)

private fun Cursor.getNullableInt(columnIndex: Int): Int? =
    if (isNull(columnIndex)) null else getInt(columnIndex)

private const val MAX_PREALLOCATED_ROWS = 10_000
