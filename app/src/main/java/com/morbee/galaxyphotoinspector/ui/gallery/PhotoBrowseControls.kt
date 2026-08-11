package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.morbee.galaxyphotoinspector.R

@Composable
internal fun SortControls(
    selected: PhotoSort,
    enabled: Boolean,
    onSelected: (PhotoSort) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.sort_current, selected.displayName()),
            style = MaterialTheme.typography.labelLarge,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(PhotoSort.entries) { choice ->
                FilterChip(
                    selected = selected == choice,
                    onClick = { onSelected(choice) },
                    enabled = enabled,
                    label = { Text(choice.displayName()) },
                )
            }
        }
    }
}

@Composable
internal fun MotionFilterControls(
    selected: BrowseMotionFilter,
    enabled: Boolean,
    onSelected: (BrowseMotionFilter) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(BrowseMotionFilter.entries) { choice ->
            FilterChip(
                selected = selected == choice,
                onClick = { onSelected(choice) },
                enabled = enabled,
                label = { Text(choice.displayName()) },
            )
        }
    }
}

@Composable
internal fun DeviceFilterControls(
    selected: BrowseDeviceFilter,
    enabled: Boolean,
    onSelected: (BrowseDeviceFilter) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(BrowseDeviceFilter.entries) { choice ->
            FilterChip(
                selected = selected == choice,
                onClick = { onSelected(choice) },
                enabled = enabled,
                label = { Text(choice.displayName()) },
            )
        }
    }
}

@Composable
internal fun ResolutionFilterControls(
    selected: BrowseResolutionFilter,
    enabled: Boolean,
    onSelected: (BrowseResolutionFilter) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(BrowseResolutionFilter.entries) { choice ->
            FilterChip(
                selected = selected == choice,
                onClick = { onSelected(choice) },
                enabled = enabled,
                label = { Text(choice.displayName()) },
            )
        }
    }
}

@Composable
private fun PhotoSort.displayName(): String = when (this) {
    PhotoSort.NEWEST -> stringResource(R.string.sort_newest)
    PhotoSort.OLDEST -> stringResource(R.string.sort_oldest)
    PhotoSort.LARGEST -> stringResource(R.string.sort_largest)
    PhotoSort.SMALLEST -> stringResource(R.string.sort_smallest)
    PhotoSort.HIGHEST_RESOLUTION -> stringResource(R.string.sort_resolution_high)
    PhotoSort.LOWEST_RESOLUTION -> stringResource(R.string.sort_resolution_low)
}

@Composable
private fun BrowseMotionFilter.displayName(): String = when (this) {
    BrowseMotionFilter.ALL -> stringResource(R.string.filter_all)
    BrowseMotionFilter.MOTION -> stringResource(R.string.motion_status_motion)
    BrowseMotionFilter.UNKNOWN -> stringResource(R.string.motion_status_unknown)
    BrowseMotionFilter.NOT_MOTION -> stringResource(R.string.motion_status_not_motion)
}

@Composable
private fun BrowseDeviceFilter.displayName(): String = when (this) {
    BrowseDeviceFilter.ALL -> stringResource(R.string.filter_all)
    BrowseDeviceFilter.CURRENT -> stringResource(R.string.current_device)
    BrowseDeviceFilter.OTHER -> stringResource(R.string.other_device)
    BrowseDeviceFilter.UNKNOWN -> stringResource(R.string.unknown)
    BrowseDeviceFilter.NON_CURRENT -> stringResource(R.string.non_current_device_filter)
}

@Composable
private fun BrowseResolutionFilter.displayName(): String = when (this) {
    BrowseResolutionFilter.ALL -> stringResource(R.string.filter_all)
    BrowseResolutionFilter.AT_LEAST_12_MP -> stringResource(R.string.resolution_at_least, 12)
    BrowseResolutionFilter.AT_LEAST_50_MP -> stringResource(R.string.resolution_at_least, 50)
    BrowseResolutionFilter.AT_LEAST_100_MP -> stringResource(R.string.resolution_at_least, 100)
}
