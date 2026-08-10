package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

data class GalleryUiState(
    val isCheckingSelection: Boolean = true,
    val selectedTree: TreeReference? = null,
    val selectedFolderName: String? = null,
    val isLoading: Boolean = false,
    val hasInspected: Boolean = false,
    val photoCount: Int = 0,
    val candidates: DuplicateCandidates = DuplicateCandidates(),
    val error: GalleryError? = null,
)

enum class GalleryError {
    ACCESS_LOST,
    SCAN_FAILED,
    LOCAL_FOLDER_REQUIRED,
}
