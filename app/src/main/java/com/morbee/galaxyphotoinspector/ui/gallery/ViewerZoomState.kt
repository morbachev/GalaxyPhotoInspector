package com.morbee.galaxyphotoinspector.ui.gallery

import kotlin.math.abs

internal data class ViewerZoomState(
    val scale: Float = MIN_VIEWER_ZOOM,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val isZoomed: Boolean
        get() = scale > VIEWER_ZOOM_EPSILON

    val needsHighResolutionPreview: Boolean
        get() = scale >= HIGH_RESOLUTION_ZOOM_THRESHOLD

    fun transformed(
        zoomChange: Float,
        panX: Float,
        panY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
    ): ViewerZoomState {
        if (!zoomChange.isFinite() || !panX.isFinite() || !panY.isFinite()) return this
        val newScale = (scale * zoomChange).coerceIn(MIN_VIEWER_ZOOM, MAX_VIEWER_ZOOM)
        if (newScale <= VIEWER_ZOOM_EPSILON) return ViewerZoomState()
        val scaleRatio = newScale / scale.coerceAtLeast(MIN_VIEWER_ZOOM)
        return ViewerZoomState(
            scale = newScale,
            offsetX = (offsetX * scaleRatio + panX).boundedOffset(viewportWidth, newScale),
            offsetY = (offsetY * scaleRatio + panY).boundedOffset(viewportHeight, newScale),
        )
    }

    fun doubleTapped(
        tapX: Float,
        tapY: Float,
        viewportWidth: Float,
        viewportHeight: Float,
    ): ViewerZoomState {
        if (isZoomed) return ViewerZoomState()
        val centerX = viewportWidth / 2f
        val centerY = viewportHeight / 2f
        return ViewerZoomState(
            scale = DOUBLE_TAP_VIEWER_ZOOM,
            offsetX = ((centerX - tapX) * (DOUBLE_TAP_VIEWER_ZOOM - 1f))
                .boundedOffset(viewportWidth, DOUBLE_TAP_VIEWER_ZOOM),
            offsetY = ((centerY - tapY) * (DOUBLE_TAP_VIEWER_ZOOM - 1f))
                .boundedOffset(viewportHeight, DOUBLE_TAP_VIEWER_ZOOM),
        )
    }
}

private fun Float.boundedOffset(viewportSide: Float, scale: Float): Float {
    if (!viewportSide.isFinite() || viewportSide <= 0f || scale <= MIN_VIEWER_ZOOM) return 0f
    val maximum = viewportSide * (scale - 1f) / 2f
    return coerceIn(-maximum, maximum).let { if (abs(it) < 0.5f) 0f else it }
}

internal const val MIN_VIEWER_ZOOM = 1f
internal const val MAX_VIEWER_ZOOM = 5f
internal const val DOUBLE_TAP_VIEWER_ZOOM = 2.5f
private const val HIGH_RESOLUTION_ZOOM_THRESHOLD = 1.15f
private const val VIEWER_ZOOM_EPSILON = 1.01f
