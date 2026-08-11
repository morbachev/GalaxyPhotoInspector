package com.morbee.galaxyphotoinspector.data.move

import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess
import com.morbee.galaxyphotoinspector.data.copy.CopyPhotoSnapshot
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCategory
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyResult
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoMoveModelsTest {
    @Test
    fun deletionSelectionContainsOnlyExactVerifiedCopySuccesses() {
        val plan = plan(photo("a"), photo("b"), photo("c"))
        val result = result(plan, successfulIndexes = listOf(0, 2), failed = 1)

        val deletion = plan.deletionSelectionFor(
            copyResult = result,
            deletionToken = 9L,
            currentSelectionGeneration = plan.selectionGeneration,
        )

        assertEquals(listOf("a", "c"), deletion?.photos?.map { it.documentId })
        assertTrue(deletion?.photos.orEmpty().none { it.documentId == "b" })
    }

    @Test
    fun forgedOrUnselectedSuccessFailsClosed() {
        val plan = plan(photo("selected"))
        val unselected = CopyPhotoSnapshot(
            documentId = "unselected",
            documentUri = "content://source/document/unselected",
            displayName = "unselected.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 100L,
            lastModifiedMillis = 1_700_000_000_000L,
        )
        val forged = result(plan, successfulIndexes = emptyList()).copy(
            succeeded = 1,
            successfulSourcePhotos = listOf(unselected),
        )

        assertNull(
            plan.deletionSelectionFor(forged, 9L, plan.selectionGeneration)
        )
    }

    @Test
    fun cancelledCopyOrGenerationMismatchNeverCreatesDeletionSelection() {
        val plan = plan(photo("a"))
        val success = result(plan, successfulIndexes = listOf(0))

        assertNull(
            plan.deletionSelectionFor(
                success.copy(cancelled = true),
                9L,
                plan.selectionGeneration,
            )
        )
        assertNull(
            plan.deletionSelectionFor(success, 9L, plan.selectionGeneration + 1L)
        )
    }

    @Test
    fun movePlanDefensivelyCopiesInputLists() {
        val plan = plan(photo("a"), photo("b"))

        val mutation = runCatching {
            @Suppress("UNCHECKED_CAST")
            (plan.deletionPhotos as MutableList).clear()
        }

        assertTrue(mutation.isFailure)
        assertEquals(listOf("a", "b"), plan.deletionPhotos.map { it.documentId })
    }

    private fun plan(vararg photos: PhotoMetadata) = newPhotoMovePlan(
        token = 7L,
        selectionGeneration = 5L,
        copyToken = 8L,
        category = PhotoCopyCategory.SELECTED_PHOTOS,
        sourceTreeUri = "content://source/tree/root",
        sourceTreeDocumentId = "primary:DCIM",
        destination = CopyDestinationAccess(
            tree = TreeReference("content://destination/tree/work"),
            documentId = "primary:Pictures/Work",
            displayName = "Work",
        ),
        photos = photos.toList(),
    )

    private fun result(
        plan: PhotoMovePlan,
        successfulIndexes: List<Int>,
        failed: Int = 0,
    ) = PhotoCopyResult(
        category = plan.copyPlan.category,
        destinationName = plan.copyPlan.destination.displayName,
        total = plan.copyPlan.photos.size,
        succeeded = successfulIndexes.size,
        failed = failed,
        skipped = plan.copyPlan.photos.size - successfulIndexes.size - failed,
        collisionRenamed = 0,
        cancelled = false,
        issues = emptyList(),
        omittedIssueCount = 0,
        successfulSourcePhotos = successfulIndexes.map(plan.copyPlan.photos::get),
    )
}

private fun photo(id: String) = PhotoMetadata(
    documentId = id,
    documentUri = "content://source/document/$id",
    displayName = "$id.jpg",
    relativePath = "Camera/$id.jpg",
    mimeType = "image/jpeg",
    sizeBytes = 100L,
    lastModifiedMillis = 1_700_000_000_000L,
)
