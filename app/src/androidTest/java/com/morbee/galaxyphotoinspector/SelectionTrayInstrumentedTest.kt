package com.morbee.galaxyphotoinspector

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.ui.gallery.SelectionTray
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectionTrayInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun zeroSelectionHidesTray() {
        composeRule.setContent {
            MaterialTheme {
                SelectionTray(
                    selectedCount = 0,
                    selectedBytes = 0L,
                    visibleSelectedCount = 0,
                    copyEligibleSelectedCount = 0,
                    destination = null,
                    controlsEnabled = true,
                    deleteEnabled = false,
                    copySupported = true,
                    onClearAll = {},
                    onSelectDestination = {},
                    onCopyVisibleSelection = {},
                    onMoveVisibleSelection = {},
                    onDeleteSelection = {},
                )
            }
        }
        composeRule.onNodeWithText("すべて解除").assertDoesNotExist()
    }

    @Test
    fun oneSelectionShowsMetadataSummary() {
        composeRule.setContent {
            MaterialTheme {
                SelectionTray(
                    selectedCount = 1,
                    selectedBytes = 1_048_576L,
                    visibleSelectedCount = 1,
                    copyEligibleSelectedCount = 1,
                    destination = null,
                    controlsEnabled = true,
                    deleteEnabled = true,
                    copySupported = true,
                    onClearAll = {},
                    onSelectDestination = {},
                    onCopyVisibleSelection = {},
                    onMoveVisibleSelection = {},
                    onDeleteSelection = {},
                )
            }
        }
        composeRule.onNodeWithText("1枚選択 · 1.0 MiB").assertIsDisplayed()
        composeRule.onNodeWithText("現在表示中: 1枚 · コピー可能: 1枚").assertIsDisplayed()
    }

    @Test
    fun trayActionsRemainExplicitAndCopyOnlyCurrentVisibleSelection() {
        var clears = 0
        var copies = 0
        var moves = 0
        composeRule.setContent {
            MaterialTheme {
                SelectionTray(
                    selectedCount = 5,
                    selectedBytes = 5_242_880L,
                    visibleSelectedCount = 3,
                    copyEligibleSelectedCount = 2,
                    destination = CopyDestinationAccess(
                        tree = TreeReference("content://selected/tree/work"),
                        documentId = "primary:Pictures/Work",
                        displayName = "Work",
                    ),
                    controlsEnabled = true,
                    deleteEnabled = true,
                    copySupported = true,
                    onClearAll = { clears++ },
                    onSelectDestination = {},
                    onCopyVisibleSelection = { copies++ },
                    onMoveVisibleSelection = { moves++ },
                    onDeleteSelection = {},
                )
            }
        }

        composeRule.onNodeWithText("すべて解除").performClick()
        composeRule.onNodeWithText("表示中の選択2枚をコピー").performClick()
        composeRule.onNodeWithText("選択中の表示対象 2件を検証して移動").performClick()

        assertEquals(1, clears)
        assertEquals(1, copies)
        assertEquals(1, moves)
    }
}
