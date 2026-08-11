package com.morbee.galaxyphotoinspector.data.playback

import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata

internal data class MotionPlaybackSnapshot(
    val documentId: String,
    val documentUri: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
    val status: MotionPhotoStatus,
    val videoOffset: Long?,
    val videoLength: Long?,
)

internal data class CurrentPlaybackDocument(
    val documentId: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
)

internal data class VerifiedMotionStructure(
    val status: MotionPhotoStatus,
    val videoOffset: Long?,
    val videoLength: Long?,
)

internal data class VerifiedPlaybackRange(
    val offset: Long,
    val length: Long,
)

internal object MotionPlaybackValidator {
    fun validate(
        snapshot: MotionPlaybackSnapshot,
        before: CurrentPlaybackDocument,
        after: CurrentPlaybackDocument,
        descriptorSize: Long,
        structure: VerifiedMotionStructure,
    ): VerifiedPlaybackRange? {
        if (snapshot.status != MotionPhotoStatus.MOTION || before != after) return null
        if (!snapshot.matches(before) || descriptorSize != before.sizeBytes) return null
        if (structure.status != MotionPhotoStatus.MOTION) return null
        val offset = snapshot.videoOffset ?: return null
        val length = snapshot.videoLength ?: return null
        if (offset != structure.videoOffset || length != structure.videoLength) return null
        val size = before.sizeBytes
        if (offset <= 0L || length <= 0L || offset > size || length > size - offset) return null
        return VerifiedPlaybackRange(offset, length)
    }

    private fun MotionPlaybackSnapshot.matches(current: CurrentPlaybackDocument): Boolean =
        documentId == current.documentId &&
            displayName == current.displayName &&
            mimeType == current.mimeType &&
            sizeBytes != null &&
            sizeBytes == current.sizeBytes &&
            lastModifiedMillis != null &&
            lastModifiedMillis > 0L &&
            lastModifiedMillis == current.lastModifiedMillis
}

internal fun PhotoMetadata.toMotionPlaybackSnapshot() = MotionPlaybackSnapshot(
    documentId = documentId,
    documentUri = documentUri,
    displayName = displayName,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    lastModifiedMillis = lastModifiedMillis,
    status = motionPhotoStatus,
    videoOffset = estimatedStillBytes,
    videoLength = estimatedMotionBytes,
)
