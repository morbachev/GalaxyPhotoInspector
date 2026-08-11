package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.AnalysisSnapshot
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoSummary
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BrowseSourceTokenTest {
    @Test
    fun selectionAndTransientStatusDoNotResetRetainedBrowseState() {
        val state = state(snapshot(analyzedAt = 10L, totalBytes = 20L))

        assertEquals(
            state.browseSourceToken(),
            state.copy(selectedPhotoIds = setOf("explicit-selection"), isUpdating = true)
                .browseSourceToken(),
        )
    }

    @Test
    fun folderOrCompletedAnalysisChangesResetRetainedBrowseState() {
        val original = state(snapshot(analyzedAt = 10L, totalBytes = 20L))
        val newAnalysis = original.copy(snapshot = snapshot(analyzedAt = 11L, totalBytes = 20L))
        val newFolder = original.copy(
            folderAccess = FolderAccess(TreeReference("content://tree/two"), canWrite = false)
        )

        assertNotEquals(original.browseSourceToken(), newAnalysis.browseSourceToken())
        assertNotEquals(original.browseSourceToken(), newFolder.browseSourceToken())
    }

    private fun state(snapshot: AnalysisSnapshot) = GalleryUiState(
        isInitializing = false,
        folderAccess = FolderAccess(TreeReference("content://tree/one"), canWrite = false),
        snapshot = snapshot,
    )

    private fun snapshot(analyzedAt: Long, totalBytes: Long) = AnalysisSnapshot(
        inspection = FolderInspection("folder", emptyList(), analyzedAtMillis = analyzedAt),
        duplicates = DuplicateCandidates(),
        motionSummary = MotionPhotoSummary(0, 0, 0, 0L, 0L),
        defaultCompressionCandidateCount = 0,
        totalFileBytes = totalBytes,
        defaultCompressionCandidateBytes = 0L,
    )
}
