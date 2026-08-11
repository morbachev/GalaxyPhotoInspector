package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess

@Composable
internal fun SelectionScopeControls(
    visibleCount: Int,
    visibleSelectedCount: Int,
    enabled: Boolean,
    onSelectAll: () -> Unit,
    onDeselectAll: () -> Unit,
) {
    if (visibleCount == 0) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = onSelectAll,
            enabled = enabled && visibleSelectedCount < visibleCount,
        ) {
            Text(stringResource(R.string.select_all_visible, visibleCount))
        }
        if (visibleSelectedCount > 0) {
            TextButton(onClick = onDeselectAll, enabled = enabled) {
                Text(stringResource(R.string.deselect_all_visible))
            }
        }
    }
}

@Composable
internal fun SelectionTray(
    selectedCount: Int,
    selectedBytes: Long,
    visibleSelectedCount: Int,
    copyEligibleSelectedCount: Int,
    destination: CopyDestinationAccess?,
    controlsEnabled: Boolean,
    deleteEnabled: Boolean,
    copySupported: Boolean,
    onClearAll: () -> Unit,
    onSelectDestination: () -> Unit,
    onCopyVisibleSelection: () -> Unit,
    onMoveVisibleSelection: () -> Unit,
    onDeleteSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selectedCount == 0) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 6.dp,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(
                            R.string.selection_tray_summary,
                            selectedCount,
                            formatTrayFileSize(selectedBytes),
                        ),
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        stringResource(
                            R.string.selection_visible_summary,
                            visibleSelectedCount,
                            copyEligibleSelectedCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onClearAll, enabled = controlsEnabled) {
                    Text(stringResource(R.string.clear_all_selection))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDeleteSelection,
                    enabled = deleteEnabled,
                ) {
                    Text(
                        stringResource(R.string.safe_delete_action),
                        color = if (deleteEnabled) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                        },
                    )
                }
                if (copySupported) {
                    Button(
                        onClick = if (destination == null) {
                            onSelectDestination
                        } else {
                            onCopyVisibleSelection
                        },
                        enabled = controlsEnabled &&
                            (destination == null || copyEligibleSelectedCount > 0),
                    ) {
                        Text(
                            if (destination == null) {
                                stringResource(R.string.select_copy_destination)
                            } else {
                                stringResource(
                                    R.string.copy_visible_selection,
                                    copyEligibleSelectedCount,
                                )
                            }
                        )
                    }
                }
            }
            if (copySupported && destination != null) {
                FilledTonalButton(
                    onClick = onMoveVisibleSelection,
                    enabled = controlsEnabled && copyEligibleSelectedCount > 0,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Text(
                        stringResource(
                            R.string.move_visible_selection,
                            copyEligibleSelectedCount,
                        )
                    )
                }
            }
        }
    }
}

private fun formatTrayFileSize(bytes: Long): String {
    val mib = bytes.coerceAtLeast(0L) / (1024.0 * 1024.0)
    return if (mib < 1_024.0) "%.1f MiB".format(mib) else "%.1f GiB".format(mib / 1_024.0)
}
