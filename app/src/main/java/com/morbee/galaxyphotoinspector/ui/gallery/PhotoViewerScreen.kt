package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnail
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnailLoader
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailPurpose
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun PhotoViewerScreen(
    session: PhotoViewerSession,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    controlsEnabled: Boolean,
    onPageSettled: (Int) -> Unit,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onRequestMotionDiagnostic: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pagerState = rememberPagerState(
        initialPage = session.currentPage.coerceIn(0, session.photos.lastIndex),
        pageCount = { session.photos.size },
    )
    LaunchedEffect(pagerState, session.photos) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect(onPageSettled)
    }
    val currentPhoto = session.photos[pagerState.currentPage.coerceIn(0, session.photos.lastIndex)]

    Surface(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .statusBarsPadding()
            .navigationBarsPadding(),
        color = Color.Black,
        contentColor = Color.White,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(
                        R.string.viewer_position,
                        pagerState.currentPage + 1,
                        session.photos.size,
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.viewer_selected_count, selectedPhotoIds.size),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = VIEWER_ADJACENT_PREFETCH_PAGES,
                key = { page -> session.photos[page].documentId },
                modifier = Modifier.weight(1f),
            ) { page ->
                val photo = session.photos[page]
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PhotoThumbnail(
                        photo = photo,
                        selectedTree = selectedTree,
                        loader = thumbnailLoader,
                        purpose = ThumbnailPurpose.PREVIEW,
                        displaySize = DpSize(500.dp, 760.dp),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            ViewerMetadataBar(
                photo = currentPhoto,
                selected = currentPhoto.documentId in selectedPhotoIds,
                selectionEnabled = selectionEnabled,
                controlsEnabled = controlsEnabled,
                onTogglePhotoSelection = onTogglePhotoSelection,
                onRequestMotionDiagnostic = onRequestMotionDiagnostic,
            )
        }
    }
}

@Composable
private fun ViewerMetadataBar(
    photo: PhotoMetadata,
    selected: Boolean,
    selectionEnabled: Boolean,
    controlsEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onRequestMotionDiagnostic: (PhotoMetadata) -> Unit,
) {
    Surface(
        color = Color(0xFF171717),
        contentColor = Color.White,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                photo.displayName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                stringResource(
                    R.string.viewer_metadata_summary,
                    formatViewerFileSize(photo.sizeBytes),
                    formatViewerResolution(photo),
                    photo.motionPhotoStatus.viewerDisplayName(),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                listOfNotNull(
                    photo.deviceOrigin.viewerDisplayName(),
                    photo.capturedAt,
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFCECECE),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { onRequestMotionDiagnostic(photo) },
                    enabled = controlsEnabled,
                ) {
                    Text(stringResource(R.string.technical_details))
                }
                FilledTonalButton(
                    onClick = { onTogglePhotoSelection(photo) },
                    enabled = selectionEnabled,
                ) {
                    Text(
                        if (selected) {
                            stringResource(R.string.viewer_selected)
                        } else {
                            stringResource(R.string.viewer_select)
                        }
                    )
                }
            }
        }
    }
}

private fun formatViewerFileSize(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return "?"
    val mib = bytes / (1024.0 * 1024.0)
    return if (mib < 1_024.0) "%.1f MiB".format(mib) else "%.1f GiB".format(mib / 1_024.0)
}

private fun formatViewerResolution(photo: PhotoMetadata): String =
    if (photo.width == null || photo.height == null) "?" else "${photo.width}×${photo.height}"

@Composable
private fun MotionPhotoStatus.viewerDisplayName(): String = when (this) {
    MotionPhotoStatus.MOTION -> stringResource(R.string.motion_status_motion)
    MotionPhotoStatus.NOT_MOTION -> stringResource(R.string.motion_status_not_motion)
    MotionPhotoStatus.UNKNOWN -> stringResource(R.string.unknown)
}

@Composable
private fun DeviceOrigin.viewerDisplayName(): String = when (this) {
    DeviceOrigin.CURRENT_DEVICE -> stringResource(R.string.current_device)
    DeviceOrigin.OTHER_DEVICE -> stringResource(R.string.other_device)
    DeviceOrigin.UNKNOWN -> stringResource(R.string.unknown)
}

internal const val VIEWER_ADJACENT_PREFETCH_PAGES = 1
