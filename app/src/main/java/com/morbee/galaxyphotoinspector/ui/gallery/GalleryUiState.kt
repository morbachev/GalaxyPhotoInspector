package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess
import com.morbee.galaxyphotoinspector.domain.model.PhotoSummary

data class GalleryUiState(
    val isCheckingAccess: Boolean = true,
    val access: PhotoAccess = PhotoAccess.DENIED,
    val isLoading: Boolean = false,
    val hasLoaded: Boolean = false,
    val photos: List<PhotoSummary> = emptyList(),
    val error: GalleryError? = null,
)

enum class GalleryError {
    PERMISSION_CHANGED,
    LOAD_FAILED,
}
