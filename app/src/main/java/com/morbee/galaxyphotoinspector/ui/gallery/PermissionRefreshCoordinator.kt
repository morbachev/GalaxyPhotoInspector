package com.morbee.galaxyphotoinspector.ui.gallery

internal class PermissionRefreshCoordinator {
    private var permissionRequestActive = false
    private var resumeObservedDuringRequest = false
    private var skipNextResume = false

    fun onPermissionRequestStarted() {
        permissionRequestActive = true
        resumeObservedDuringRequest = false
        skipNextResume = false
    }

    fun onPermissionResult() {
        permissionRequestActive = false
        skipNextResume = !resumeObservedDuringRequest
    }

    fun shouldRefreshOnResume(): Boolean = when {
        permissionRequestActive -> {
            resumeObservedDuringRequest = true
            false
        }

        skipNextResume -> {
            skipNextResume = false
            false
        }

        else -> true
    }
}
