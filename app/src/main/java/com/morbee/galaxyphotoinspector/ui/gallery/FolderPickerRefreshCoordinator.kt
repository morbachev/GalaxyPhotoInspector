package com.morbee.galaxyphotoinspector.ui.gallery

internal class FolderPickerRefreshCoordinator {
    private var pickerActive = false
    private var resumeObservedDuringPicker = false
    private var skipNextResume = false

    fun onPickerStarted() {
        pickerActive = true
        resumeObservedDuringPicker = false
        skipNextResume = false
    }

    fun onPickerResult() {
        pickerActive = false
        skipNextResume = !resumeObservedDuringPicker
    }

    fun shouldRefreshOnResume(): Boolean = when {
        pickerActive -> {
            resumeObservedDuringPicker = true
            false
        }

        skipNextResume -> {
            skipNextResume = false
            false
        }

        else -> true
    }
}
