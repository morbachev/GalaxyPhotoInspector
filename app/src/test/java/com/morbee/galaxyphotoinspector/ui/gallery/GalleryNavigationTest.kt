package com.morbee.galaxyphotoinspector.ui.gallery

import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryNavigationTest {
    @Test
    fun topLevelListsReturnToOverview() {
        listOf(
            GalleryView.MOTION,
            GalleryView.COMPRESSION,
            GalleryView.DUPLICATE_GROUPS,
        ).forEach { view ->
            assertEquals(GalleryView.OVERVIEW, view.backDestination(false))
        }
    }

    @Test
    fun duplicateDetailReturnsThroughGroupsThenOverview() {
        val groups = GalleryView.DUPLICATE_DETAIL.backDestination(false)

        assertEquals(GalleryView.DUPLICATE_GROUPS, groups)
        assertEquals(GalleryView.OVERVIEW, groups.backDestination(false))
    }

    @Test
    fun motionDiagnosticReturnsThroughMotionThenOverview() {
        val motion = GalleryView.MOTION_DIAGNOSTIC.backDestination(false)

        assertEquals(GalleryView.MOTION, motion)
        assertEquals(GalleryView.OVERVIEW, motion.backDestination(false))
    }

    @Test
    fun overviewRemainsOverviewSoUninterceptedSystemBackCanFinishActivity() {
        assertEquals(GalleryView.OVERVIEW, GalleryView.OVERVIEW.backDestination(false))
    }

    @Test
    fun everyActiveDeletionPhaseLocksEveryCurrentDestination() {
        DeletionPhase.entries.filterNot { it == DeletionPhase.IDLE }.forEach { phase ->
            val locked = GalleryUiState(
                isInitializing = false,
                deletionPhase = phase,
            ).deletionControlsLocked
            GalleryView.entries.forEach { view ->
                assertEquals("$phase must lock $view", view, view.backDestination(locked))
            }
        }
    }
}
