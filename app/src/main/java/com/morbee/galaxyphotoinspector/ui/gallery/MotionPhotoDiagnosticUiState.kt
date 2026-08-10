package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata

sealed interface MotionPhotoDiagnosticUiState {
    data object Idle : MotionPhotoDiagnosticUiState
    data class Loading(val photo: PhotoMetadata) : MotionPhotoDiagnosticUiState
    data class Ready(
        val report: MotionPhotoDiagnostic,
        val copiedToClipboard: Boolean = false,
    ) : MotionPhotoDiagnosticUiState
    data class Failed(val photo: PhotoMetadata) : MotionPhotoDiagnosticUiState
}
