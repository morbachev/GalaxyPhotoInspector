package com.morbee.galaxyphotoinspector.data.deletion

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoDeletionTransactionValidatorTest {
    @Test
    fun selectionSnapshotDefensivelyCopiesAndCannotBeMutated() {
        val mutablePhotos = mutableListOf(photo("selected"))
        val snapshot = selection(*mutablePhotos.toTypedArray())
        mutablePhotos.clear()

        val mutationFailure = runCatching {
            @Suppress("UNCHECKED_CAST")
            (snapshot.photos as MutableList<DeletionPhotoSnapshot>).clear()
        }.exceptionOrNull()

        assertEquals(1, snapshot.photos.size)
        assertTrue(mutationFailure is UnsupportedOperationException)
    }

    @Test
    fun threeResolvedItemsCreateExactThreeItemSubset() = runTest {
        val photos = arrayOf(photo("a"), photo("b"), photo("c"))
        val resolver = FakeResolver().apply { photos.forEach(::resolve) }

        val result = validator(resolver).prepare(selection(*photos))
            as DeletionPreparationResult.Ready

        assertEquals(3, result.prepared.resolvedCount)
        assertEquals(photos.map { it.documentId }, result.prepared.photos.map { it.documentId })
    }

    @Test
    fun oneUnresolvedItemIsExcludedBeforeAppConfirmation() = runTest {
        val first = photo("first")
        val second = photo("second")
        val third = photo("third")
        val resolver = FakeResolver().apply {
            resolve(first)
            unresolved(second, MediaStoreResolutionStatus.NOT_FOUND)
            resolve(third)
        }

        val result = validator(resolver).prepare(selection(first, second, third))
            as DeletionPreparationResult.Ready

        assertEquals(3, result.prepared.selectedCount)
        assertEquals(2, result.prepared.resolvedCount)
        assertEquals(listOf("first", "third"), result.prepared.photos.map { it.documentId })
        assertEquals(1, result.prepared.resolutionSummary.unresolvedByStatus[
            MediaStoreResolutionStatus.NOT_FOUND
        ])
    }

    @Test
    fun noResolvedItemsReturnsDiagnosticAndNoPreparedRequest() = runTest {
        val snapshot = photo("missing")
        val resolver = FakeResolver().apply {
            unresolved(snapshot, MediaStoreResolutionStatus.NOT_FOUND)
        }

        val result = validator(resolver).prepare(selection(snapshot))

        assertTrue(result is DeletionPreparationResult.NoResolvableItems)
    }

    @Test
    fun finalValidationDetectsChangeAfterAppConfirmation() = runTest {
        val snapshot = photo("changed")
        val resolver = FakeResolver().apply { resolve(snapshot) }
        val validator = validator(resolver)
        val prepared = (validator.prepare(selection(snapshot)) as
            DeletionPreparationResult.Ready).prepared
        resolver.unresolved(snapshot, MediaStoreResolutionStatus.STALE_METADATA)

        val result = validator.finalize(prepared)

        assertTrue(result is DeletionFinalizationResult.StaleOrUnverifiable)
    }

    @Test
    fun changedMediaStoreGenerationAfterPrepareFailsFinalIdentityComparison() = runTest {
        val snapshot = photo("generation")
        val resolver = FakeResolver().apply { resolve(snapshot, generation = 1L) }
        val validator = validator(resolver)
        val prepared = (validator.prepare(selection(snapshot)) as
            DeletionPreparationResult.Ready).prepared
        resolver.resolve(snapshot, generation = 2L)

        assertTrue(
            validator.finalize(prepared) is DeletionFinalizationResult.StaleOrUnverifiable
        )
    }

    @Test
    fun unselectedPhotoIsNeverResolvedOrIncluded() = runTest {
        val selected = photo("selected")
        val unselected = photo("unselected")
        val resolver = FakeResolver().apply { resolve(selected); resolve(unselected) }

        val result = validator(resolver).prepare(selection(selected))
            as DeletionPreparationResult.Ready

        assertEquals(listOf(selected.documentUri), resolver.requested)
        assertEquals(1, result.prepared.verifiedTargets.size)
    }

    private fun validator(resolver: FakeResolver) = PhotoDeletionTransactionValidator(resolver)
}

private class FakeResolver : MediaStoreDeleteUriResolver {
    val values = mutableMapOf<String, MediaStoreDeleteUriResolution>()
    val requested = mutableListOf<String>()

    fun resolve(photo: DeletionPhotoSnapshot, generation: Long = 1L) {
        val identity = current(photo).copy(mediaStoreGenerationModified = generation)
        values[photo.documentUri] = MediaStoreDeleteUriResolution.Resolved(
            identity,
            diagnostic(MediaStoreResolutionStatus.RESOLVED),
        )
    }

    fun unresolved(photo: DeletionPhotoSnapshot, status: MediaStoreResolutionStatus) {
        values[photo.documentUri] = MediaStoreDeleteUriResolution.Unresolved(diagnostic(status))
    }

    override suspend fun resolve(
        selectedTreeUri: String,
        snapshot: DeletionPhotoSnapshot,
    ): MediaStoreDeleteUriResolution {
        requested += snapshot.documentUri
        return values[snapshot.documentUri] ?: MediaStoreDeleteUriResolution.Unresolved(
            diagnostic(MediaStoreResolutionStatus.NOT_FOUND)
        )
    }
}

private fun diagnostic(status: MediaStoreResolutionStatus) = MediaStoreResolutionDiagnostic(
    status = status,
    strategy = if (status == MediaStoreResolutionStatus.RESOLVED) {
        MediaStoreResolutionStrategy.DIRECT_DOCUMENT_CONVERSION
    } else MediaStoreResolutionStrategy.NONE,
    matchedRowCount = if (status == MediaStoreResolutionStatus.RESOLVED) 1 else 0,
    candidateVolume = "external_primary",
    matchingKeys = emptySet(),
    digestStatus = DigestRevalidationStatus.NOT_REQUIRED,
)

private fun selection(vararg photos: DeletionPhotoSnapshot) = DeletionSelectionSnapshot(
    token = 1L,
    selectionGeneration = 1L,
    selectedTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADCIM",
    photos = photos.toList(),
)

private fun photo(id: String) = DeletionPhotoSnapshot(
    documentId = id,
    documentUri = "content://source/document/$id",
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
    mediaUri = "content://media/external_primary/images/media/${snapshot.documentId.hashCode()}",
    mediaStoreVolume = "external_primary",
    mediaStoreId = kotlin.math.abs(snapshot.documentId.hashCode().toLong()),
    mediaStoreModifiedSeconds = 1_700_000_000L,
)
