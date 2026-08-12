package com.morbee.galaxyphotoinspector.data.move

import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCategory
import com.morbee.galaxyphotoinspector.domain.analysis.PhotoContentAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoMoveEligibilityVerifierTest {
    @Test
    fun cachedMotionPhotoIsRejectedWhenCurrentContentReclassifiesNotMotion() = runTest {
        val cached = photo().copy(motionPhotoStatus = MotionPhotoStatus.MOTION)
        val verifier = CurrentPhotoMoveEligibilityVerifier(
            analyzer = PhotoContentAnalyzer { current, _ ->
                current.copy(motionPhotoStatus = MotionPhotoStatus.NOT_MOTION)
            },
            currentDevice = DeviceIdentity("samsung", "SM-S938B"),
        )

        assertFalse(verifier.isCurrentlyEligible(cached, PhotoCopyCategory.MOTION_PHOTO))
    }

    @Test
    fun currentlyReanalyzedMotionPhotoRemainsEligible() = runTest {
        val verifier = CurrentPhotoMoveEligibilityVerifier(
            analyzer = PhotoContentAnalyzer { current, _ ->
                current.copy(motionPhotoStatus = MotionPhotoStatus.MOTION)
            },
            currentDevice = DeviceIdentity("samsung", "SM-S938B"),
        )

        assertTrue(verifier.isCurrentlyEligible(photo(), PhotoCopyCategory.MOTION_PHOTO))
    }
}

private fun photo() = PhotoMetadata(
    documentId = "primary:DCIM/Camera/a.jpg",
    documentUri = "content://source/a",
    displayName = "a.jpg",
    relativePath = "a.jpg",
    mimeType = "image/jpeg",
    sizeBytes = 100L,
    lastModifiedMillis = 1_700_000_000_000L,
)
