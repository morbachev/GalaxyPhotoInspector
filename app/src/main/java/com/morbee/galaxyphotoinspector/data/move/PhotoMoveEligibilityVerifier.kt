package com.morbee.galaxyphotoinspector.data.move

import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCategory
import com.morbee.galaxyphotoinspector.domain.analysis.PhotoContentAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata

fun interface PhotoMoveEligibilityVerifier {
    suspend fun isCurrentlyEligible(photo: PhotoMetadata, category: PhotoCopyCategory): Boolean
}

/** Re-reads source content before Move so an incremental-cache classification is never trusted. */
class CurrentPhotoMoveEligibilityVerifier(
    private val analyzer: PhotoContentAnalyzer,
    private val currentDevice: DeviceIdentity,
) : PhotoMoveEligibilityVerifier {
    override suspend fun isCurrentlyEligible(
        photo: PhotoMetadata,
        category: PhotoCopyCategory,
    ): Boolean {
        val current = analyzer.analyze(photo, currentDevice)
        if (current.analysisIssue != null) return false
        return when (category) {
            PhotoCopyCategory.MOTION_PHOTO ->
                current.motionPhotoStatus == MotionPhotoStatus.MOTION
            PhotoCopyCategory.COMPRESSION_CANDIDATE ->
                current.deviceOrigin != DeviceOrigin.CURRENT_DEVICE
            PhotoCopyCategory.SELECTED_PHOTOS -> true
        }
    }
}
