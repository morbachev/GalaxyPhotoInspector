package com.morbee.galaxyphotoinspector.ui.thumbnail

import android.graphics.Bitmap
import androidx.core.net.toUri
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

enum class ThumbnailPurpose(val maximumSidePixels: Int) {
    GRID(384),
    PREVIEW(1_600),
    ZOOM(3_072),
}

data class ThumbnailPixelSize(
    val width: Int,
    val height: Int,
) {
    fun boundedFor(purpose: ThumbnailPurpose): ThumbnailPixelSize {
        val safeWidth = width.coerceIn(MIN_THUMBNAIL_SIDE_PX, purpose.maximumSidePixels)
        val safeHeight = height.coerceIn(MIN_THUMBNAIL_SIDE_PX, purpose.maximumSidePixels)
        return ThumbnailPixelSize(safeWidth, safeHeight)
    }
}

data class PhotoThumbnailIdentity(
    val selectedTreeUri: String,
    val selectedTreeDocumentId: String,
    val documentId: String,
    val documentUri: String,
    val sizeBytes: Long?,
    val lastModifiedMillis: Long?,
    val mimeType: String,
)

data class PhotoThumbnailRequest(
    val identity: PhotoThumbnailIdentity,
    val purpose: ThumbnailPurpose,
    val requestedSize: ThumbnailPixelSize,
) {
    fun bounded(): PhotoThumbnailRequest = copy(requestedSize = requestedSize.boundedFor(purpose))
}

enum class ThumbnailFailureReason {
    INVALID_SCOPE,
    STALE_SOURCE,
    MISSING,
    ACCESS_DENIED,
    UNSUPPORTED,
    UNAVAILABLE,
}

sealed interface ThumbnailResult<out T> {
    data class Ready<T>(val value: T, val fromMemoryCache: Boolean) : ThumbnailResult<T>
    data class Failed(val reason: ThumbnailFailureReason) : ThumbnailResult<Nothing>
}

interface PhotoThumbnailLoader {
    suspend fun load(request: PhotoThumbnailRequest): ThumbnailResult<Bitmap>

    fun clearMemory()

    fun close() = Unit
}

fun PhotoMetadata.thumbnailIdentity(tree: TreeReference): PhotoThumbnailIdentity =
    PhotoThumbnailIdentity(
        selectedTreeUri = tree.value,
        selectedTreeDocumentId = runCatching {
            android.provider.DocumentsContract.getTreeDocumentId(tree.value.toUri())
        }.getOrDefault(""),
        documentId = documentId,
        documentUri = documentUri,
        sizeBytes = sizeBytes,
        lastModifiedMillis = lastModifiedMillis,
        mimeType = mimeType,
    )

internal data class ThumbnailCacheKey(
    val identity: PhotoThumbnailIdentity,
    val purpose: ThumbnailPurpose,
    val width: Int,
    val height: Int,
)

internal fun PhotoThumbnailRequest.cacheKey(): ThumbnailCacheKey {
    val bounded = bounded()
    return ThumbnailCacheKey(
        identity = bounded.identity,
        purpose = bounded.purpose,
        width = bounded.requestedSize.width,
        height = bounded.requestedSize.height,
    )
}

const val THUMBNAIL_MEMORY_CACHE_BYTES = 24L * 1024L * 1024L
const val PREVIEW_MEMORY_CACHE_BYTES = 64L * 1024L * 1024L
const val TOTAL_IMAGE_MEMORY_BUDGET_BYTES =
    THUMBNAIL_MEMORY_CACHE_BYTES + PREVIEW_MEMORY_CACHE_BYTES
private const val MIN_THUMBNAIL_SIDE_PX = 64
