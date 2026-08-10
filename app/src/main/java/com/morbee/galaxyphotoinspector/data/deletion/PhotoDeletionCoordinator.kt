package com.morbee.galaxyphotoinspector.data.deletion

import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * The only production component allowed to prepare an OS-confirmed photo deletion request.
 * It never deletes a document directly and never falls back to a SAF write operation.
 */
class PhotoDeletionCoordinator(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val applicationContext = context.applicationContext

    suspend fun prepare(selectedPhotos: List<PhotoMetadata>): PreparedPhotoDeletion =
        withContext(ioDispatcher) {
            require(selectedPhotos.isNotEmpty()) { "At least one explicitly selected photo is required." }
            if (selectedPhotos.size > MAX_DELETE_REQUEST_ITEMS) {
                throw TooManyPhotosSelectedException(MAX_DELETE_REQUEST_ITEMS)
            }

            val mediaUris = LinkedHashMap<String, Uri>(selectedPhotos.size)
            selectedPhotos.forEachIndexed { index, photo ->
                if (index % CANCELLATION_CHECK_INTERVAL == 0) {
                    currentCoroutineContext().ensureActive()
                }
                val mediaUri = try {
                    MediaStore.getMediaUri(applicationContext, Uri.parse(photo.documentUri))
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    null
                }
                if (mediaUri?.scheme == "content" && mediaUri.authority == MediaStore.AUTHORITY) {
                    mediaUris.putIfAbsent(mediaUri.toString(), mediaUri)
                }
            }
            currentCoroutineContext().ensureActive()

            PreparedPhotoDeletion(
                selectedCount = selectedPhotos.size,
                mediaUris = mediaUris.values.toList(),
            )
        }

    fun createDeleteIntentSender(prepared: PreparedPhotoDeletion): IntentSender {
        require(prepared.deletableCount in 1..MAX_DELETE_REQUEST_ITEMS) {
            "The prepared request must contain 1..$MAX_DELETE_REQUEST_ITEMS media items."
        }
        return MediaStore.createDeleteRequest(
            applicationContext.contentResolver,
            prepared.mediaUris,
        ).intentSender
    }
}

class TooManyPhotosSelectedException(val maximum: Int) : IllegalArgumentException()

class PreparedPhotoDeletion internal constructor(
    val selectedCount: Int,
    internal val mediaUris: List<Uri>,
) {
    val deletableCount: Int = mediaUris.size
    val unavailableCount: Int = selectedCount - deletableCount
}

const val MAX_DELETE_REQUEST_ITEMS = 2_000
private const val CANCELLATION_CHECK_INTERVAL = 32
