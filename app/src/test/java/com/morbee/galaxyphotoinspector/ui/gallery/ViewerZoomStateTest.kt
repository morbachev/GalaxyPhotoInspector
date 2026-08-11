package com.morbee.galaxyphotoinspector.ui.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerZoomStateTest {
    @Test
    fun zoomIsBoundedAndReturningToFitClearsPan() {
        val zoomed = ViewerZoomState().transformed(
            zoomChange = 100f,
            panX = 10_000f,
            panY = -10_000f,
            viewportWidth = 1_000f,
            viewportHeight = 2_000f,
        )
        val fitted = zoomed.transformed(
            zoomChange = 0.001f,
            panX = 100f,
            panY = 100f,
            viewportWidth = 1_000f,
            viewportHeight = 2_000f,
        )

        assertEquals(MAX_VIEWER_ZOOM, zoomed.scale)
        assertEquals(2_000f, zoomed.offsetX)
        assertEquals(-4_000f, zoomed.offsetY)
        assertEquals(ViewerZoomState(), fitted)
    }

    @Test
    fun doubleTapZoomsAroundTapAndSecondDoubleTapResets() {
        val zoomed = ViewerZoomState().doubleTapped(
            tapX = 0f,
            tapY = 0f,
            viewportWidth = 1_000f,
            viewportHeight = 2_000f,
        )

        assertEquals(DOUBLE_TAP_VIEWER_ZOOM, zoomed.scale)
        assertTrue(zoomed.offsetX > 0f)
        assertTrue(zoomed.offsetY > 0f)
        assertEquals(
            ViewerZoomState(),
            zoomed.doubleTapped(500f, 1_000f, 1_000f, 2_000f),
        )
    }

    @Test
    fun highResolutionStartsOnlyAfterActualZoom() {
        val tinyChange = ViewerZoomState().transformed(1.05f, 0f, 0f, 1_000f, 1_000f)
        val zoomed = ViewerZoomState().transformed(1.5f, 0f, 0f, 1_000f, 1_000f)

        assertTrue(tinyChange.isZoomed)
        assertFalse(tinyChange.needsHighResolutionPreview)
        assertTrue(zoomed.needsHighResolutionPreview)
    }

    @Test
    fun invalidGestureValuesCannotCorruptState() {
        val current = ViewerZoomState(scale = 2f, offsetX = 10f, offsetY = 20f)

        assertEquals(
            current,
            current.transformed(Float.NaN, 0f, 0f, 1_000f, 1_000f),
        )
    }
}
