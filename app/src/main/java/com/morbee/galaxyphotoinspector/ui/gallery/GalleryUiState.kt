package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.AnalysisProgress
import com.morbee.galaxyphotoinspector.domain.model.AnalysisSnapshot
import com.morbee.galaxyphotoinspector.domain.model.FolderAccess

data class GalleryUiState(
    val isInitializing: Boolean = true,
    val folderAccess: FolderAccess? = null,
    val snapshot: AnalysisSnapshot? = null,
    val isAnalyzing: Boolean = false,
    val isUpdating: Boolean = false,
    val progress: AnalysisProgress? = null,
    val error: GalleryError? = null,
    val wasCancelled: Boolean = false,
    val selectedPhotoIds: Set<String> = emptySet(),
    val selectionLimitReached: Boolean = false,
    val deletionOutcome: DeletionOutcome? = null,
    val analysisResultOrigin: AnalysisResultOrigin? = null,
    val deletionPhase: DeletionPhase = DeletionPhase.IDLE,
) {
    val deletionControlsLocked: Boolean
        get() = deletionPhase != DeletionPhase.IDLE

    val canSelectForDeletion: Boolean
        get() = analysisResultOrigin == AnalysisResultOrigin.CURRENTLY_SCANNED &&
            !isAnalyzing &&
            !deletionControlsLocked
}

enum class AnalysisResultOrigin {
    CACHE_ONLY,
    CURRENTLY_SCANNED,
}

enum class DeletionPhase {
    IDLE,
    PREPARING,
    AWAITING_APP_CONFIRMATION,
    FINAL_VALIDATION,
    AWAITING_OS_RESULT,
}

enum class GalleryError {
    ACCESS_LOST,
    SCAN_FAILED,
    CACHE_FAILED,
    LOCAL_FOLDER_REQUIRED,
}

enum class DeletionOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    STALE_REANALYSIS_REQUIRED,
}
