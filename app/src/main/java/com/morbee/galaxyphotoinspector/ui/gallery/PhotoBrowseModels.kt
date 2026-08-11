package com.morbee.galaxyphotoinspector.ui.gallery

import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import java.util.Collections
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal enum class PhotoSort {
    NEWEST,
    OLDEST,
    LARGEST,
    SMALLEST,
    HIGHEST_RESOLUTION,
    LOWEST_RESOLUTION,
}

internal enum class BrowseMotionFilter(val status: MotionPhotoStatus?) {
    ALL(null),
    MOTION(MotionPhotoStatus.MOTION),
    UNKNOWN(MotionPhotoStatus.UNKNOWN),
    NOT_MOTION(MotionPhotoStatus.NOT_MOTION),
}

internal enum class BrowseDeviceFilter {
    ALL,
    CURRENT,
    OTHER,
    UNKNOWN,
    NON_CURRENT,
}

internal enum class BrowseResolutionFilter(val minimumPixels: Long?) {
    ALL(null),
    AT_LEAST_12_MP(12_000_000L),
    AT_LEAST_50_MP(50_000_000L),
    AT_LEAST_100_MP(100_000_000L),
}

internal data class PhotoBrowseQuery(
    val sort: PhotoSort,
    val motion: BrowseMotionFilter = BrowseMotionFilter.ALL,
    val device: BrowseDeviceFilter = BrowseDeviceFilter.ALL,
    val minimumSizeBytes: Long? = null,
    val resolution: BrowseResolutionFilter = BrowseResolutionFilter.ALL,
)

/** Pure O(n log n) browse transform. Every comparator ends with a stable document-ID tie-break. */
internal fun browsePhotos(
    source: List<PhotoMetadata>,
    query: PhotoBrowseQuery,
): List<PhotoMetadata> = source.asSequence()
    .filter { photo -> query.motion.status == null || photo.motionPhotoStatus == query.motion.status }
    .filter { photo -> photo.matches(query.device) }
    .filter { photo ->
        query.minimumSizeBytes == null ||
            (photo.sizeBytes != null && photo.sizeBytes >= query.minimumSizeBytes)
    }
    .filter { photo ->
        val minimumPixels = query.resolution.minimumPixels
        minimumPixels == null || photo.resolutionPixels()?.let { it >= minimumPixels } == true
    }
    .sortedWith(query.sort.comparator())
    .toList()

private fun PhotoMetadata.matches(filter: BrowseDeviceFilter): Boolean = when (filter) {
    BrowseDeviceFilter.ALL -> true
    BrowseDeviceFilter.CURRENT -> deviceOrigin == DeviceOrigin.CURRENT_DEVICE
    BrowseDeviceFilter.OTHER -> deviceOrigin == DeviceOrigin.OTHER_DEVICE
    BrowseDeviceFilter.UNKNOWN -> deviceOrigin == DeviceOrigin.UNKNOWN
    BrowseDeviceFilter.NON_CURRENT -> deviceOrigin != DeviceOrigin.CURRENT_DEVICE
}

private fun PhotoSort.comparator(): Comparator<PhotoMetadata> = when (this) {
    PhotoSort.NEWEST -> compareByDescending<PhotoMetadata> {
        it.chronologyKey() ?: Long.MIN_VALUE
    }.thenBy(PhotoMetadata::documentId)
    PhotoSort.OLDEST -> compareBy<PhotoMetadata> {
        it.chronologyKey() ?: Long.MAX_VALUE
    }.thenBy(PhotoMetadata::documentId)
    PhotoSort.LARGEST -> compareByDescending<PhotoMetadata> {
        it.sizeBytes ?: Long.MIN_VALUE
    }.thenBy(PhotoMetadata::documentId)
    PhotoSort.SMALLEST -> compareBy<PhotoMetadata> {
        it.sizeBytes ?: Long.MAX_VALUE
    }.thenBy(PhotoMetadata::documentId)
    PhotoSort.HIGHEST_RESOLUTION -> compareByDescending<PhotoMetadata> {
        it.resolutionPixels() ?: Long.MIN_VALUE
    }.thenBy(PhotoMetadata::documentId)
    PhotoSort.LOWEST_RESOLUTION -> compareBy<PhotoMetadata> {
        it.resolutionPixels() ?: Long.MAX_VALUE
    }.thenBy(PhotoMetadata::documentId)
}

private fun PhotoMetadata.chronologyKey(): Long? {
    val capturedMillis = capturedAt?.let { value ->
        runCatching {
            LocalDateTime.parse(value, EXIF_DATE_TIME_FORMAT)
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        }.getOrNull()
    }
    return capturedMillis ?: lastModifiedMillis
}

internal fun PhotoMetadata.resolutionPixels(): Long? {
    val safeWidth = width?.takeIf { it > 0 } ?: return null
    val safeHeight = height?.takeIf { it > 0 } ?: return null
    return safeWidth.toLong() * safeHeight.toLong()
}

enum class PhotoViewerOrigin {
    MOTION,
    COMPRESSION,
    MANUAL,
    DUPLICATE_DETAIL,
}

/** Frozen ordered page model. It contains metadata references only, never Bitmap or file bytes. */
class PhotoViewerSession private constructor(
    val origin: PhotoViewerOrigin,
    photos: List<PhotoMetadata>,
    val currentPage: Int,
) {
    val photos: List<PhotoMetadata> = photos
    val currentPhoto: PhotoMetadata
        get() = photos[currentPage]

    fun moveTo(page: Int): PhotoViewerSession =
        PhotoViewerSession(origin, photos, page.coerceIn(0, photos.lastIndex))

    fun pageAtOffset(offset: Int): PhotoMetadata =
        photos[(currentPage + offset).coerceIn(0, photos.lastIndex)]

    companion object {
        fun create(
            origin: PhotoViewerOrigin,
            orderedPhotos: List<PhotoMetadata>,
            openedDocumentId: String,
        ): PhotoViewerSession? {
            if (orderedPhotos.isEmpty()) return null
            if (orderedPhotos.distinctBy(PhotoMetadata::documentId).size != orderedPhotos.size) {
                return null
            }
            val initialPage = orderedPhotos.indexOfFirst { it.documentId == openedDocumentId }
            if (initialPage < 0) return null
            val immutable = Collections.unmodifiableList(ArrayList(orderedPhotos))
            return PhotoViewerSession(origin, immutable, initialPage)
        }
    }
}

internal data class SelectionSummary(
    val count: Int,
    val totalBytes: Long,
)

internal fun selectionSummary(photos: Collection<PhotoMetadata>): SelectionSummary =
    SelectionSummary(
        count = photos.size,
        totalBytes = photos.sumOf { it.sizeBytes ?: 0L },
    )

private val EXIF_DATE_TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
