package com.morbee.galaxyphotoinspector.data.deletion

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoDeletionTransactionValidatorTest {
    @Test
    fun selectionSnapshotDefensivelyCopiesAndCannotBeMutated() {
        val mutablePhotos = mutableListOf(photo("selected"))
        val snapshot = DeletionSelectionSnapshot(
            token = 1L,
            selectionGeneration = 1L,
            selectedTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM",
            photos = mutablePhotos,
        )
        mutablePhotos.clear()

        val mutationFailure = runCatching {
            @Suppress("UNCHECKED_CAST")
            (snapshot.photos as MutableList<DeletionPhotoSnapshot>).clear()
        }.exceptionOrNull()

        assertEquals(1, snapshot.photos.size)
        assertTrue(mutationFailure is UnsupportedOperationException)
    }

    @Test
    fun missingCurrentFileRejectsWholeRequest() = runTest {
        val source = FakeCurrentPhotoSource()
        val result = validator(source).prepare(selection(photo("missing")))

        assertTrue(result is DeletionPreparationResult.StaleOrUnverifiable)
        assertEquals(1, source.requested.size)
    }

    @Test
    fun replacedFileAtSameUriAndPathRejectsWholeRequest() = runTest {
        val snapshot = photo("replaced")
        val source = FakeCurrentPhotoSource(
            snapshot.documentUri to current(snapshot).copy(
                displayName = "different.jpg",
                mimeType = "image/png",
            )
        )

        val result = validator(source).prepare(selection(snapshot))

        assertTrue(result is DeletionPreparationResult.StaleOrUnverifiable)
    }

    @Test
    fun changedSizeRejectsWholeRequest() = runTest {
        val snapshot = photo("size")
        val source = FakeCurrentPhotoSource(
            snapshot.documentUri to current(snapshot).copy(sizeBytes = snapshot.sizeBytes!! + 1L)
        )

        val result = validator(source).prepare(selection(snapshot))

        assertTrue(result is DeletionPreparationResult.StaleOrUnverifiable)
    }

    @Test
    fun changedLastModifiedRejectsWholeRequest() = runTest {
        val snapshot = photo("modified")
        val source = FakeCurrentPhotoSource(
            snapshot.documentUri to current(snapshot).copy(
                lastModifiedMillis = snapshot.lastModifiedMillis!! + 1L
            )
        )

        val result = validator(source).prepare(selection(snapshot))

        assertTrue(result is DeletionPreparationResult.StaleOrUnverifiable)
    }

    @Test
    fun anyMismatchRejectsBatchInsteadOfPartiallyDeleting() = runTest {
        val first = photo("first")
        val second = photo("second")
        val source = FakeCurrentPhotoSource(
            first.documentUri to current(first),
            second.documentUri to current(second).copy(sizeBytes = 999L),
        )

        val result = validator(source).prepare(selection(first, second))

        assertTrue(result is DeletionPreparationResult.StaleOrUnverifiable)
    }

    @Test
    fun finalValidationDetectsChangeAfterAppConfirmation() = runTest {
        val snapshot = photo("changed-after-prepare")
        val source = FakeCurrentPhotoSource(snapshot.documentUri to current(snapshot))
        val prepared = (validator(source).prepare(selection(snapshot)) as
            DeletionPreparationResult.Ready).prepared
        source.values[snapshot.documentUri] = current(snapshot).copy(
            lastModifiedMillis = snapshot.lastModifiedMillis!! + 5L
        )

        val result = validator(source).finalize(prepared)

        assertTrue(result is DeletionFinalizationResult.StaleOrUnverifiable)
    }

    @Test
    fun unselectedPhotoIsNeverIncludedInValidatedUriSet() = runTest {
        val selected = photo("selected")
        val unselected = photo("unselected")
        val source = FakeCurrentPhotoSource(
            selected.documentUri to current(selected),
            unselected.documentUri to current(unselected),
        )

        val result = validator(source).prepare(selection(selected))
            as DeletionPreparationResult.Ready

        assertEquals(listOf(selected.documentUri), source.requested)
        assertEquals(
            listOf("content://media/external/images/media/1"),
            result.prepared.verifiedTargets.map(CurrentPhotoIdentity::mediaUri),
        )
    }

    private fun validator(source: FakeCurrentPhotoSource) =
        PhotoDeletionTransactionValidator(source)
}

private class FakeCurrentPhotoSource(
    vararg entries: Pair<String, CurrentPhotoIdentity>,
) : CurrentPhotoIdentitySource {
    val values = entries.toMap().toMutableMap()
    val requested = mutableListOf<String>()

    override suspend fun readCurrent(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): CurrentPhotoIdentity? {
        requested += snapshot.documentUri
        return values[snapshot.documentUri]
    }
}

private fun selection(vararg photos: DeletionPhotoSnapshot) = DeletionSelectionSnapshot(
    token = 1L,
    selectionGeneration = 1L,
    selectedTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM",
    photos = photos.toList(),
)

private fun photo(id: String) = DeletionPhotoSnapshot(
    documentId = "primary:DCIM/$id.jpg",
    documentUri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM/" +
        "document/primary%3ADCIM%2F$id.jpg",
    displayName = "$id.jpg",
    relativePath = "Camera/$id.jpg",
    mimeType = "image/jpeg",
    sizeBytes = 100L,
    lastModifiedMillis = 1_700_000_000_000L,
)

private fun current(snapshot: DeletionPhotoSnapshot) = CurrentPhotoIdentity(
    documentId = snapshot.documentId,
    documentUri = snapshot.documentUri,
    displayName = snapshot.displayName,
    mimeType = snapshot.mimeType,
    sizeBytes = snapshot.sizeBytes,
    lastModifiedMillis = snapshot.lastModifiedMillis,
    mediaUri = "content://media/external/images/media/1",
    mediaStoreVolume = "external",
    mediaStoreId = 1L,
)
