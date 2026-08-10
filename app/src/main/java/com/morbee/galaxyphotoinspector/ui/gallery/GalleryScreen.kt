package com.morbee.galaxyphotoinspector.ui.gallery

import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.data.permission.AndroidPhotoAccessProvider
import com.morbee.galaxyphotoinspector.domain.model.PhotoAccess
import com.morbee.galaxyphotoinspector.domain.model.PhotoSummary
import com.morbee.galaxyphotoinspector.ui.theme.GalaxyPhotoInspectorTheme

@Composable
fun GalleryRoute(
    viewModel: GalleryViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val refreshCoordinator = remember { PermissionRefreshCoordinator() }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refreshCoordinator.onPermissionResult()
        viewModel.refresh()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (refreshCoordinator.shouldRefreshOnResume()) {
            viewModel.refresh()
        }
    }

    GalleryScreen(
        uiState = uiState,
        onRequestPhotoAccess = {
            refreshCoordinator.onPermissionRequestStarted()
            permissionLauncher.launch(AndroidPhotoAccessProvider.requiredPermissions)
        },
        onRetry = viewModel::refresh,
        onPhotoAccessChanged = viewModel::onPhotoAccessFailure,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    uiState: GalleryUiState,
    onRequestPhotoAccess: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onPhotoAccessChanged: () -> Unit = {},
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(text = stringResource(R.string.gallery_title))
                        if (uiState.hasLoaded) {
                            Text(
                                text = stringResource(R.string.photo_count, uiState.photos.size),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            )
        },
    ) { innerPadding ->
        GalleryContent(
            uiState = uiState,
            onRequestPhotoAccess = onRequestPhotoAccess,
            onRetry = onRetry,
            onPhotoAccessChanged = onPhotoAccessChanged,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@Composable
private fun GalleryContent(
    uiState: GalleryUiState,
    onRequestPhotoAccess: () -> Unit,
    onRetry: () -> Unit,
    onPhotoAccessChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        uiState.isCheckingAccess || (uiState.isLoading && !uiState.hasLoaded) -> {
            CenteredMessage(modifier = modifier) {
                CircularProgressIndicator()
                Text(text = stringResource(R.string.loading_photos))
            }
        }

        uiState.error != null -> {
            CenteredMessage(modifier = modifier) {
                Text(
                    text = when (uiState.error) {
                        GalleryError.PERMISSION_CHANGED -> stringResource(R.string.photo_permission_changed)
                        GalleryError.LOAD_FAILED -> stringResource(R.string.photo_load_failed)
                    }
                )
                Button(
                    onClick = when (uiState.error) {
                        GalleryError.PERMISSION_CHANGED -> onRequestPhotoAccess
                        GalleryError.LOAD_FAILED -> onRetry
                    }
                ) {
                    Text(
                        text = when (uiState.error) {
                            GalleryError.PERMISSION_CHANGED -> stringResource(R.string.grant_photo_access)
                            GalleryError.LOAD_FAILED -> stringResource(R.string.retry)
                        }
                    )
                }
            }
        }

        uiState.access == PhotoAccess.DENIED -> {
            CenteredMessage(modifier = modifier) {
                Text(
                    text = stringResource(R.string.photo_permission_title),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(text = stringResource(R.string.photo_permission_description))
                Button(onClick = onRequestPhotoAccess) {
                    Text(text = stringResource(R.string.grant_photo_access))
                }
            }
        }

        else -> {
            Column(modifier = modifier) {
                if (uiState.access == PhotoAccess.PARTIAL) {
                    PartialAccessBanner(onChangeSelection = onRequestPhotoAccess)
                }
                if (uiState.photos.isEmpty()) {
                    CenteredMessage(modifier = Modifier.fillMaxSize()) {
                        Text(text = stringResource(R.string.no_photos_found))
                    }
                } else {
                    PhotoGrid(
                        photos = uiState.photos,
                        onPhotoAccessChanged = onPhotoAccessChanged,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CenteredMessage(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

@Composable
private fun PartialAccessBanner(
    onChangeSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(text = stringResource(R.string.partial_photo_access))
            TextButton(
                onClick = onChangeSelection,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(text = stringResource(R.string.change_photo_selection))
            }
        }
    }
}

@Composable
private fun PhotoGrid(
    photos: List<PhotoSummary>,
    onPhotoAccessChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 120.dp),
        modifier = modifier,
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(
            items = photos,
            key = PhotoSummary::id,
        ) { photo ->
            PhotoCard(
                photo = photo,
                onPhotoAccessChanged = onPhotoAccessChanged,
            )
        }
    }
}

@Composable
private fun PhotoCard(
    photo: PhotoSummary,
    onPhotoAccessChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f),
        shape = RoundedCornerShape(8.dp),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            PhotoThumbnail(
                photo = photo,
                onPhotoAccessChanged = onPhotoAccessChanged,
                modifier = Modifier.fillMaxSize(),
            )
            Text(
                text = photo.displayName,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PhotoThumbnail(
    photo: PhotoSummary,
    onPhotoAccessChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentResolver = LocalContext.current.contentResolver
    val thumbnailLoader = remember(contentResolver) {
        ContentResolverThumbnailLoader(contentResolver)
    }
    var measuredSize by remember(photo.uri) { mutableStateOf(IntSize.Zero) }
    val requestSize = measuredSize.toThumbnailRequestSize()
    val thumbnailState by produceState<ThumbnailState>(
        initialValue = ThumbnailState.Loading,
        key1 = photo.uri,
        key2 = requestSize,
    ) {
        if (requestSize == null) return@produceState
        value = when (val result = loadThumbnailResult { thumbnailLoader.load(photo.uri, requestSize) }) {
            is ThumbnailLoadResult.Loaded -> ThumbnailState.Loaded(result.value)
            ThumbnailLoadResult.PermissionChanged -> {
                onPhotoAccessChanged()
                ThumbnailState.Unavailable
            }
            ThumbnailLoadResult.Unavailable -> ThumbnailState.Unavailable
        }
    }
    val measuredModifier = modifier.onSizeChanged { measuredSize = it }

    when (val state = thumbnailState) {
        is ThumbnailState.Loaded -> Image(
            bitmap = state.bitmap,
            contentDescription = photo.displayName,
            modifier = measuredModifier,
            contentScale = ContentScale.Crop,
        )

        ThumbnailState.Loading,
        ThumbnailState.Unavailable -> {
            Box(
                modifier = measuredModifier.background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (state == ThumbnailState.Unavailable) {
                    Text(
                        text = stringResource(R.string.thumbnail_unavailable),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

private sealed interface ThumbnailState {
    data object Loading : ThumbnailState

    data object Unavailable : ThumbnailState

    data class Loaded(val bitmap: ImageBitmap) : ThumbnailState
}

private fun IntSize.toThumbnailRequestSize(): Size? {
    if (width <= 0 || height <= 0) return null
    return Size(
        width.coerceAtMost(MAX_THUMBNAIL_EDGE_PX),
        height.coerceAtMost(MAX_THUMBNAIL_EDGE_PX),
    )
}

private const val MAX_THUMBNAIL_EDGE_PX = 512

@Preview(showBackground = true)
@Composable
private fun PermissionPreview() {
    GalaxyPhotoInspectorTheme {
        GalleryScreen(
            uiState = GalleryUiState(
                isCheckingAccess = false,
                access = PhotoAccess.DENIED,
            ),
            onRequestPhotoAccess = {},
            onRetry = {},
        )
    }
}
