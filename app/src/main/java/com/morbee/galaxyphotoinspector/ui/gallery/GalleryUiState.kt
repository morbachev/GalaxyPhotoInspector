package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyPlan
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyProgress
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyResult
import com.morbee.galaxyphotoinspector.data.deletion.MAX_DELETE_REQUEST_ITEMS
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
    val selectedPhotoBytes: Long = 0L,
    val selectionLimitReached: Boolean = false,
    val deletionOutcome: DeletionOutcome? = null,
    val analysisResultOrigin: AnalysisResultOrigin? = null,
    val deletionPhase: DeletionPhase = DeletionPhase.IDLE,
    val copyDestination: CopyDestinationAccess? = null,
    val copyPhase: CopyPhase = CopyPhase.IDLE,
    val pendingCopyPlan: PhotoCopyPlan? = null,
    val copyProgress: PhotoCopyProgress? = null,
    val copyResult: PhotoCopyResult? = null,
    val copyError: CopyError? = null,
    val copyCancellationRequested: Boolean = false,
    val viewerSession: PhotoViewerSession? = null,
) {
    val deletionControlsLocked: Boolean
        get() = deletionPhase != DeletionPhase.IDLE

    val copyControlsLocked: Boolean
        get() = copyPhase != CopyPhase.IDLE

    val allMutatingControlsLocked: Boolean
        get() = deletionControlsLocked || copyControlsLocked

    val canSelectForDeletion: Boolean
        get() = analysisResultOrigin == AnalysisResultOrigin.CURRENTLY_SCANNED &&
            !isAnalyzing &&
            !allMutatingControlsLocked

    val canDeleteSelection: Boolean
        get() = canSelectForDeletion && selectedPhotoIds.isNotEmpty() &&
            selectedPhotoIds.size <= MAX_DELETE_REQUEST_ITEMS

    val deleteSelectionExceedsBatchLimit: Boolean
        get() = selectedPhotoIds.size > MAX_DELETE_REQUEST_ITEMS

    val canPrepareCopy: Boolean
        get() = analysisResultOrigin == AnalysisResultOrigin.CURRENTLY_SCANNED &&
            !isAnalyzing &&
            !allMutatingControlsLocked &&
            copyDestination != null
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

enum class CopyPhase {
    IDLE,
    AWAITING_CONFIRMATION,
    COPYING,
}

enum class CopyError {
    DESTINATION_OVERLAPS_SOURCE,
    DESTINATION_ACCESS_FAILED,
    DESTINATION_NOT_SELECTED,
    NO_ELIGIBLE_PHOTOS,
    COPY_FAILED,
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
