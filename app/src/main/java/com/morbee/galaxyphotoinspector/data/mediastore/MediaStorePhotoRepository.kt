package com.morbee.galaxyphotoinspector.data.mediastore

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.provider.MediaStore
import com.morbee.galaxyphotoinspector.domain.model.PhotoSummary
import com.morbee.galaxyphotoinspector.domain.repository.PhotoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaStorePhotoRepository(
    private val contentResolver: ContentResolver,
) : PhotoRepository {

    override suspend fun getPhotos(): List<PhotoSummary> = withContext(Dispatchers.IO) {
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

        contentResolver.query(collection, projection, null, null, sortOrder)?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val mimeTypeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val widthColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val heightColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val relativePathColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)

            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val dateTakenMillis = cursor.getNullableLong(dateTakenColumn)
                        ?: cursor.getNullableLong(dateAddedColumn)?.times(1_000L)
                    add(
                        PhotoSummary(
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
                    )
                }
            }
        }.orEmpty()
    }
}

private fun Cursor.getNullableLong(columnIndex: Int): Long? =
    if (isNull(columnIndex)) null else getLong(columnIndex)

private fun Cursor.getNullableInt(columnIndex: Int): Int? =
    if (isNull(columnIndex)) null else getInt(columnIndex)
