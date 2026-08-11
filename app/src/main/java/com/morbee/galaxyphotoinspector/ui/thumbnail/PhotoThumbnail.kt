package com.morbee.galaxyphotoinspector.ui.thumbnail

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference

/** A lifecycle-bound, bounded thumbnail request. Leaving composition cancels its coroutine. */
@Composable
fun PhotoThumbnail(
    photo: PhotoMetadata,
    selectedTree: TreeReference,
    loader: PhotoThumbnailLoader,
    purpose: ThumbnailPurpose,
    displaySize: DpSize,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val density = LocalDensity.current
    val pixelSize = with(density) {
        ThumbnailPixelSize(
            width = displaySize.width.roundToPx(),
            height = displaySize.height.roundToPx(),
        )
    }
    val request = rememberThumbnailRequest(photo, selectedTree, purpose, pixelSize)
    val result by produceState<ThumbnailResult<android.graphics.Bitmap>?>(
        initialValue = null,
        key1 = loader,
        key2 = request,
    ) {
        value = loader.load(request)
    }
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        when (val current = result) {
            is ThumbnailResult.Ready -> Image(
                bitmap = current.value.asImageBitmap(),
                contentDescription = stringResource(R.string.photo_thumbnail_description),
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )

            is ThumbnailResult.Failed -> ThumbnailPlaceholder(current.reason)
            null -> CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
internal fun rememberThumbnailRequest(
    photo: PhotoMetadata,
    selectedTree: TreeReference,
    purpose: ThumbnailPurpose,
    pixelSize: ThumbnailPixelSize,
): PhotoThumbnailRequest = androidx.compose.runtime.remember(
    photo.documentId,
    photo.documentUri,
    photo.sizeBytes,
    photo.lastModifiedMillis,
    selectedTree,
    purpose,
    pixelSize,
) {
    PhotoThumbnailRequest(
        identity = photo.thumbnailIdentity(selectedTree),
        purpose = purpose,
        requestedSize = pixelSize,
    ).bounded()
}

@Composable
internal fun rememberThumbnailRequest(
    photo: PhotoMetadata,
    selectedTree: TreeReference,
    purpose: ThumbnailPurpose,
    displaySize: DpSize,
): PhotoThumbnailRequest {
    val density = LocalDensity.current
    val pixelSize = with(density) {
        ThumbnailPixelSize(
            width = displaySize.width.roundToPx(),
            height = displaySize.height.roundToPx(),
        )
    }
    return rememberThumbnailRequest(photo, selectedTree, purpose, pixelSize)
}

@Composable
private fun ThumbnailPlaceholder(reason: ThumbnailFailureReason) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_photo_library_24),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = when (reason) {
                ThumbnailFailureReason.STALE_SOURCE -> stringResource(R.string.thumbnail_stale)
                ThumbnailFailureReason.MISSING -> stringResource(R.string.thumbnail_missing)
                ThumbnailFailureReason.ACCESS_DENIED,
                ThumbnailFailureReason.INVALID_SCOPE,
                -> stringResource(R.string.thumbnail_access_unavailable)
                ThumbnailFailureReason.UNSUPPORTED -> stringResource(R.string.thumbnail_unsupported)
                ThumbnailFailureReason.UNAVAILABLE -> stringResource(R.string.thumbnail_unavailable)
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
