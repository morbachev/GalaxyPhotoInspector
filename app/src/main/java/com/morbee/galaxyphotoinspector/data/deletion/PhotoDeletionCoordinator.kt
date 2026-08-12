package com.morbee.galaxyphotoinspector.data.deletion

import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The only production component allowed to create an OS-confirmed photo deletion request.
 * It never deletes a source directly and never falls back to a SAF write operation.
 */
class PhotoDeletionCoordinator(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PhotoDeletionPreparer {
    private val applicationContext = context.applicationContext
    private val validator = PhotoDeletionTransactionValidator(
        DefaultMediaStoreDeleteUriResolver(
            AndroidMediaStoreDeleteUriGateway(applicationContext, ioDispatcher)
        )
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

    /** Repeats the complete row and source check immediately before an OS request is created. */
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
            "The final immutable subset must be fully revalidated."
        }
        require(finalized.mediaUris.size in 1..MAX_DELETE_REQUEST_ITEMS) {
            "The request must contain 1..$MAX_DELETE_REQUEST_ITEMS media items."
        }
        val mediaUris = finalized.mediaUris.map { value ->
            Uri.parse(value).also { uri ->
                require(uri.scheme == ContentResolver.SCHEME_CONTENT)
                require(uri.authority == MediaStore.AUTHORITY)
                require(uri.pathSegments.lastOrNull()?.toLongOrNull() != null)
            }
        }
        return MediaStore.createDeleteRequest(
            applicationContext.contentResolver,
            mediaUris,
        ).intentSender
    }
}

class TooManyPhotosSelectedException(val maximum: Int) : IllegalArgumentException()

const val MAX_DELETE_REQUEST_ITEMS = 2_000
