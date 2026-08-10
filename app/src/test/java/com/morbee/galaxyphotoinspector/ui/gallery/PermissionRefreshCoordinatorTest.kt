package com.morbee.galaxyphotoinspector.ui.gallery

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionRefreshCoordinatorTest {
    @Test
    fun resumeBeforePermissionCallbackDoesNotDuplicateRefresh() {
        val coordinator = PermissionRefreshCoordinator()
        coordinator.onPermissionRequestStarted()

        assertFalse(coordinator.shouldRefreshOnResume())
        coordinator.onPermissionResult()

        assertTrue(coordinator.shouldRefreshOnResume())
    }

    @Test
    fun permissionCallbackBeforeResumeSkipsThatResumeRefresh() {
        val coordinator = PermissionRefreshCoordinator()
        coordinator.onPermissionRequestStarted()
        coordinator.onPermissionResult()

        assertFalse(coordinator.shouldRefreshOnResume())
        assertTrue(coordinator.shouldRefreshOnResume())
    }
}
