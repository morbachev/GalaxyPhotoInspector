package com.morbee.galaxyphotoinspector.ui.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPickerRefreshCoordinatorTest {
    @Test
    fun pickerCallbackThenResumeSkipsDuplicateRefresh() {
        val coordinator = FolderPickerRefreshCoordinator()

        coordinator.onPickerStarted()
        coordinator.onPickerResult()

        assertFalse(coordinator.shouldRefreshOnResume())
        assertTrue(coordinator.shouldRefreshOnResume())
    }

    @Test
    fun resumeDuringPickerThenCallbackDoesNotSkipLaterResume() {
        val coordinator = FolderPickerRefreshCoordinator()

        coordinator.onPickerStarted()
        assertFalse(coordinator.shouldRefreshOnResume())
        coordinator.onPickerResult()

        assertTrue(coordinator.shouldRefreshOnResume())
    }
}
