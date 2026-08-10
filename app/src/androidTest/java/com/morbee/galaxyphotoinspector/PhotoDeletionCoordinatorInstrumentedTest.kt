package com.morbee.galaxyphotoinspector

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.morbee.galaxyphotoinspector.data.deletion.CurrentPhotoIdentity
import com.morbee.galaxyphotoinspector.data.deletion.DeletionPhotoSnapshot
import com.morbee.galaxyphotoinspector.data.deletion.DeletionPreparationResult
import com.morbee.galaxyphotoinspector.data.deletion.DeletionRequestAuthorization
import com.morbee.galaxyphotoinspector.data.deletion.DeletionSelectionSnapshot
import com.morbee.galaxyphotoinspector.data.deletion.FinalizedPhotoDeletion
import com.morbee.galaxyphotoinspector.data.deletion.MAX_DELETE_REQUEST_ITEMS
import com.morbee.galaxyphotoinspector.data.deletion.PhotoDeletionCoordinator
import com.morbee.galaxyphotoinspector.data.deletion.TooManyPhotosSelectedException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoDeletionCoordinatorInstrumentedTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun unsupportedSyntheticDocumentUriRejectsWholeRequestWithoutFallbackDeletion() = runBlocking {
        val result = PhotoDeletionCoordinator(context).prepare(selection(photo("unsupported")))

        assertTrue(result is DeletionPreparationResult.StaleOrUnverifiable)
    }

    @Test
    fun moreThanOsRequestLimitIsRejectedBeforeProviderQuery() = runBlocking {
        val selected = List(MAX_DELETE_REQUEST_ITEMS + 1) { index -> photo(index.toString()) }

        val failure = runCatching {
            PhotoDeletionCoordinator(context).prepare(selection(*selected.toTypedArray()))
        }.exceptionOrNull()

        assertTrue(failure is TooManyPhotosSelectedException)
    }

    @Test
    fun mismatchedAuthorizationFailsBeforeCreateDeleteRequest() {
        val selection = selection(photo("selected"))
        val target = CurrentPhotoIdentity(
            documentId = selection.photos.single().documentId,
            documentUri = selection.photos.single().documentUri,
            displayName = selection.photos.single().displayName,
            mimeType = selection.photos.single().mimeType,
            sizeBytes = selection.photos.single().sizeBytes,
            lastModifiedMillis = selection.photos.single().lastModifiedMillis,
            mediaUri = "content://media/external/images/media/1",
            mediaStoreVolume = "external",
            mediaStoreId = 1L,
        )
        val finalized = FinalizedPhotoDeletion(selection, listOf(target))
        val wrongAuthorization = DeletionRequestAuthorization(
            token = selection.token + 1L,
            selectionGeneration = selection.selectionGeneration,
            mediaUris = listOf(target.mediaUri),
        )

        val failure = runCatching {
            PhotoDeletionCoordinator(context).createDeleteIntentSender(
                finalized,
                wrongAuthorization,
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
    }

    private fun selection(vararg photos: DeletionPhotoSnapshot) = DeletionSelectionSnapshot(
        token = 1L,
        selectionGeneration = 1L,
        selectedTreeUri =
            "content://com.android.externalstorage.documents/tree/primary%3ADCIM",
        photos = photos.toList(),
    )

    private fun photo(id: String) = DeletionPhotoSnapshot(
        documentId = "primary:DCIM/$id.jpg",
        documentUri = "content://synthetic.invalid.documents/document/$id",
        displayName = "$id.jpg",
        relativePath = "$id.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1L,
        lastModifiedMillis = 1_700_000_000_000L,
    )
}
