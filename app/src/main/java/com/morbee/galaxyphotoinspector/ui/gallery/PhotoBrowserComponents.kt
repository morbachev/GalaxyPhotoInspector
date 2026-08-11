package com.morbee.galaxyphotoinspector.ui.gallery

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnail
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnailLoader
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailPurpose
import androidx.compose.ui.res.stringResource
import com.morbee.galaxyphotoinspector.R

@Composable
internal fun PhotoGrid(
    photos: List<PhotoMetadata>,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    controlsEnabled: Boolean,
    state: LazyGridState,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onOpenPhoto: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
    header: (LazyGridScope.() -> Unit)? = null,
    footer: (LazyGridScope.() -> Unit)? = null,
    badge: @Composable (PhotoMetadata) -> String? = { null },
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 144.dp),
        state = state,
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
    ) {
        header?.invoke(this)
        items(items = photos, key = PhotoMetadata::documentId) { photo ->
            PhotoGridCard(
                photo = photo,
                selectedTree = selectedTree,
                thumbnailLoader = thumbnailLoader,
                selected = photo.documentId in selectedPhotoIds,
                selectionEnabled = selectionEnabled,
                controlsEnabled = controlsEnabled,
                badge = badge(photo),
                onTogglePhotoSelection = onTogglePhotoSelection,
                onOpenPhoto = onOpenPhoto,
            )
        }
        footer?.invoke(this)
    }
}

@Composable
internal fun PhotoGridCard(
    photo: PhotoMetadata,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    selected: Boolean,
    selectionEnabled: Boolean,
    controlsEnabled: Boolean,
    badge: String?,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onOpenPhoto: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectionDescription = stringResource(R.string.select_photo_for_actions)
    Card(
        onClick = { onOpenPhoto(photo) },
        enabled = controlsEnabled,
        modifier = modifier.fillMaxWidth(),
        border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }
        ),
    ) {
        Box {
            PhotoThumbnail(
                photo = photo,
                selectedTree = selectedTree,
                loader = thumbnailLoader,
                purpose = ThumbnailPurpose.GRID,
                displaySize = DpSize(180.dp, 150.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.15f),
            )
            Checkbox(
                checked = selected,
                onCheckedChange = { onTogglePhotoSelection(photo) },
                enabled = selectionEnabled,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .semantics { contentDescription = selectionDescription },
            )
            badge?.let {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.94f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp),
                ) {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
        }
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = photo.displayName,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = formatGridFileSize(photo.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (selected) {
                    Text(
                        text = "選択中",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

private fun formatGridFileSize(bytes: Long?): String {
    if (bytes == null || bytes < 0L) return "容量不明"
    val mib = bytes / (1024.0 * 1024.0)
    return if (mib < 1024.0) "%.1f MiB".format(mib) else "%.1f GiB".format(mib / 1024.0)
}
