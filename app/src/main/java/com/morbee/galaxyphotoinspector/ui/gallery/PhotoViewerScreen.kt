package com.morbee.galaxyphotoinspector.ui.gallery

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.data.playback.MotionPhotoPlaybackCoordinator
import com.morbee.galaxyphotoinspector.data.playback.MotionPlaybackPreparationResult
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnailLoader
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailResult
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailFailureReason
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailPurpose
import com.morbee.galaxyphotoinspector.ui.thumbnail.rememberThumbnailRequest
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun PhotoViewerScreen(
    session: PhotoViewerSession,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    playbackCoordinator: MotionPhotoPlaybackCoordinator,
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
    var zoomedPage by remember(session.photos) { mutableStateOf<Int?>(null) }
    LaunchedEffect(pagerState.currentPage) {
        if (zoomedPage != pagerState.currentPage) zoomedPage = null
    }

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
                userScrollEnabled = zoomedPage != pagerState.currentPage,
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
                    ProgressiveZoomablePhoto(
                        photo = photo,
                        selectedTree = selectedTree,
                        loader = thumbnailLoader,
                        playbackCoordinator = playbackCoordinator,
                        controlsEnabled = controlsEnabled,
                        onInteractionLockChanged = { locked ->
                            if (locked) {
                                zoomedPage = page
                            } else if (zoomedPage == page) {
                                zoomedPage = null
                            }
                        },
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
private fun ProgressiveZoomablePhoto(
    photo: PhotoMetadata,
    selectedTree: TreeReference,
    loader: PhotoThumbnailLoader,
    playbackCoordinator: MotionPhotoPlaybackCoordinator,
    controlsEnabled: Boolean,
    onInteractionLockChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var viewport by remember(photo.documentId) { mutableStateOf(IntSize.Zero) }
    var zoom by remember(photo.documentId) { mutableStateOf(ViewerZoomState()) }
    var playbackState by remember(photo.documentId) {
        mutableStateOf(MotionPlaybackUiState.IDLE)
    }
    var surfaceHolder by remember(photo.documentId) { mutableStateOf<SurfaceHolder?>(null) }
    var mediaPlayer by remember(photo.documentId) { mutableStateOf<MediaPlayer?>(null) }
    val playbackBusy = playbackState == MotionPlaybackUiState.PREPARING ||
        playbackState == MotionPlaybackUiState.PLAYING
    LaunchedEffect(zoom.isZoomed, playbackBusy) {
        onInteractionLockChanged(zoom.isZoomed || playbackBusy)
    }
    val releasePlayback: (MotionPlaybackUiState) -> Unit = { nextState ->
        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) runCatching { player.release() }
        playbackState = nextState
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, photo.documentId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                releasePlayback(MotionPlaybackUiState.IDLE)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            val player = mediaPlayer
            mediaPlayer = null
            if (player != null) runCatching { player.release() }
        }
    }

    LaunchedEffect(playbackState, surfaceHolder, photo.documentId) {
        val holder = surfaceHolder
        if (playbackState != MotionPlaybackUiState.PREPARING ||
            holder == null || mediaPlayer != null
        ) return@LaunchedEffect
        val player = MediaPlayer()
        mediaPlayer = player
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
        )
        player.setDisplay(holder)
        player.setOnPreparedListener { prepared ->
            if (mediaPlayer === prepared && playbackState == MotionPlaybackUiState.PREPARING) {
                playbackState = MotionPlaybackUiState.PLAYING
                prepared.start()
            }
        }
        player.setOnCompletionListener { completed ->
            if (mediaPlayer === completed) releasePlayback(MotionPlaybackUiState.IDLE)
        }
        player.setOnErrorListener { failed, _, _ ->
            if (mediaPlayer === failed) releasePlayback(MotionPlaybackUiState.FAILED)
            true
        }
        when (playbackCoordinator.configure(player, photo, selectedTree)) {
            MotionPlaybackPreparationResult.READY -> {
                if (mediaPlayer === player) {
                    runCatching { player.prepareAsync() }.onFailure {
                        releasePlayback(MotionPlaybackUiState.FAILED)
                    }
                }
            }
            MotionPlaybackPreparationResult.STALE_OR_UNVERIFIABLE,
            MotionPlaybackPreparationResult.UNSUPPORTED_SOURCE,
            -> if (mediaPlayer === player) releasePlayback(MotionPlaybackUiState.FAILED)
        }
    }

    val previewRequest = rememberThumbnailRequest(
        photo = photo,
        selectedTree = selectedTree,
        purpose = ThumbnailPurpose.PREVIEW,
        displaySize = DpSize(600.dp, 900.dp),
    )
    val previewResult by produceState<ThumbnailResult<Bitmap>?>(
        initialValue = null,
        key1 = loader,
        key2 = previewRequest,
    ) {
        value = loader.load(previewRequest)
    }
    val zoomRequest = rememberThumbnailRequest(
        photo = photo,
        selectedTree = selectedTree,
        purpose = ThumbnailPurpose.ZOOM,
        displaySize = DpSize(1_024.dp, 1_024.dp),
    )
    val highResolutionResult by produceState<ThumbnailResult<Bitmap>?>(
        initialValue = null,
        key1 = loader,
        key2 = zoomRequest,
        key3 = zoom.needsHighResolutionPreview,
    ) {
        value = if (zoom.needsHighResolutionPreview) loader.load(zoomRequest) else null
    }
    val displayed = (highResolutionResult as? ThumbnailResult.Ready)?.value
        ?: (previewResult as? ThumbnailResult.Ready)?.value

    Box(
        modifier = modifier
            .background(Color.Black)
            .onSizeChanged { viewport = it }
            .pointerInput(photo.documentId, zoom.isZoomed, viewport, playbackBusy) {
                if (playbackBusy) return@pointerInput
                if (zoom.isZoomed) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        zoom = zoom.transformed(
                            zoomChange = zoomChange,
                            panX = pan.x,
                            panY = pan.y,
                            viewportWidth = viewport.width.toFloat(),
                            viewportHeight = viewport.height.toFloat(),
                        )
                    }
                } else {
                    awaitEachGesture {
                        var multiTouchStarted = false
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) {
                                multiTouchStarted = true
                            }
                            if (multiTouchStarted) {
                                val pan = event.calculatePan()
                                zoom = zoom.transformed(
                                    zoomChange = event.calculateZoom(),
                                    panX = pan.x,
                                    panY = pan.y,
                                    viewportWidth = viewport.width.toFloat(),
                                    viewportHeight = viewport.height.toFloat(),
                                )
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
            }
            .pointerInput(photo.documentId, viewport) {
                detectTapGestures(
                    onDoubleTap = { tap ->
                        zoom = zoom.doubleTapped(
                            tapX = tap.x,
                            tapY = tap.y,
                            viewportWidth = viewport.width.toFloat(),
                            viewportHeight = viewport.height.toFloat(),
                        )
                    }
                )
            }
            .graphicsLayer { clip = true },
        contentAlignment = Alignment.Center,
    ) {
        if (playbackBusy) {
            AndroidView(
                factory = { context ->
                    SurfaceView(context).also { view ->
                        view.holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(holder: SurfaceHolder) {
                                surfaceHolder = holder
                            }

                            override fun surfaceChanged(
                                holder: SurfaceHolder,
                                format: Int,
                                width: Int,
                                height: Int,
                            ) = Unit

                            override fun surfaceDestroyed(holder: SurfaceHolder) {
                                if (surfaceHolder === holder) surfaceHolder = null
                                releasePlayback(MotionPlaybackUiState.IDLE)
                            }
                        })
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        } else if (displayed != null) {
            Image(
                bitmap = displayed.asImageBitmap(),
                contentDescription = stringResource(R.string.photo_thumbnail_description),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.offsetX
                        translationY = zoom.offsetY
                    },
            )
        } else {
            when {
                previewResult is ThumbnailResult.Failed -> Text(
                    (previewResult as ThumbnailResult.Failed).reason.viewerMessage(),
                    color = Color.White,
                )
                else -> CircularProgressIndicator(color = Color.White)
            }
        }
        if (zoom.needsHighResolutionPreview && highResolutionResult == null && displayed != null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp),
                color = Color.White,
                strokeWidth = 2.dp,
            )
        }
        if (photo.motionPhotoStatus == MotionPhotoStatus.MOTION) {
            FilledTonalButton(
                onClick = {
                    if (playbackBusy) {
                        releasePlayback(MotionPlaybackUiState.IDLE)
                    } else {
                        zoom = ViewerZoomState()
                        playbackState = MotionPlaybackUiState.PREPARING
                    }
                },
                enabled = controlsEnabled,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
            ) {
                Text(
                    if (playbackBusy) {
                        stringResource(R.string.motion_playback_stop)
                    } else {
                        stringResource(R.string.motion_playback_start)
                    }
                )
            }
        }
        if (playbackState == MotionPlaybackUiState.PREPARING) {
            CircularProgressIndicator(color = Color.White)
        }
        if (playbackState == MotionPlaybackUiState.FAILED) {
            Text(
                stringResource(R.string.motion_playback_failed),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(16.dp),
                color = Color.White,
            )
        }
    }
}

private enum class MotionPlaybackUiState {
    IDLE,
    PREPARING,
    PLAYING,
    FAILED,
}

@Composable
private fun ThumbnailFailureReason.viewerMessage(): String = when (this) {
    ThumbnailFailureReason.STALE_SOURCE -> stringResource(R.string.thumbnail_stale)
    ThumbnailFailureReason.MISSING -> stringResource(R.string.thumbnail_missing)
    ThumbnailFailureReason.ACCESS_DENIED,
    ThumbnailFailureReason.INVALID_SCOPE,
    -> stringResource(R.string.thumbnail_access_unavailable)
    ThumbnailFailureReason.UNSUPPORTED -> stringResource(R.string.thumbnail_unsupported)
    ThumbnailFailureReason.UNAVAILABLE -> stringResource(R.string.thumbnail_unavailable)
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
                stringResource(R.string.viewer_zoom_hint),
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFCECECE),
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
    MotionPhotoStatus.UNKNOWN -> stringResource(R.string.motion_status_unknown)
}

@Composable
private fun DeviceOrigin.viewerDisplayName(): String = when (this) {
    DeviceOrigin.CURRENT_DEVICE -> stringResource(R.string.current_device)
    DeviceOrigin.OTHER_DEVICE -> stringResource(R.string.other_device)
    DeviceOrigin.UNKNOWN -> stringResource(R.string.unknown)
}

internal const val VIEWER_ADJACENT_PREFETCH_PAGES = 1
