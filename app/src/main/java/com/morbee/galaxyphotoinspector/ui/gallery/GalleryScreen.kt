package com.morbee.galaxyphotoinspector.ui.gallery

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.data.copy.CopyDestinationAccess
import com.morbee.galaxyphotoinspector.data.copy.CopyIssueKind
import com.morbee.galaxyphotoinspector.data.copy.OpenCopyDestinationTreeGrant
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCategory
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyPlan
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyResult
import com.morbee.galaxyphotoinspector.data.deletion.DeletionFinalizationResult
import com.morbee.galaxyphotoinspector.data.deletion.DeletionPreparationResult
import com.morbee.galaxyphotoinspector.data.deletion.DeletionResolutionSummary
import com.morbee.galaxyphotoinspector.data.deletion.PhotoDeletionCoordinator
import com.morbee.galaxyphotoinspector.data.deletion.PreparedPhotoDeletion
import com.morbee.galaxyphotoinspector.data.move.PhotoMoveOutcome
import com.morbee.galaxyphotoinspector.data.move.PhotoMovePlan
import com.morbee.galaxyphotoinspector.data.move.PhotoMoveResult
import com.morbee.galaxyphotoinspector.data.playback.MotionPhotoPlaybackCoordinator
import com.morbee.galaxyphotoinspector.data.saf.OpenDocumentTreeGrant
import com.morbee.galaxyphotoinspector.domain.analysis.MotionPhotoDiagnosticAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.AnalysisPhase
import com.morbee.galaxyphotoinspector.domain.model.AnalysisSnapshot
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidateGroup
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoDiagnostic
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoEvidence
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnail
import com.morbee.galaxyphotoinspector.ui.thumbnail.PhotoThumbnailLoader
import com.morbee.galaxyphotoinspector.ui.thumbnail.ThumbnailPurpose
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GalleryRoute(
    viewModel: GalleryViewModel,
    deletionCoordinator: PhotoDeletionCoordinator,
    motionPhotoDiagnosticAnalyzer: MotionPhotoDiagnosticAnalyzer,
    motionPhotoPlaybackCoordinator: MotionPhotoPlaybackCoordinator,
    thumbnailLoader: PhotoThumbnailLoader,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    var deletionPreparationFailed by remember { mutableStateOf(false) }
    var diagnosticState by remember {
        mutableStateOf<MotionPhotoDiagnosticUiState>(MotionPhotoDiagnosticUiState.Idle)
    }
    var diagnosticJob by remember { mutableStateOf<Job?>(null) }
    val context = LocalContext.current
    val diagnosticClipLabel = stringResource(R.string.motion_diagnostic_clip_label)
    val folderLauncher = rememberLauncherForActivityResult(OpenDocumentTreeGrant()) { access ->
        if (access != null) viewModel.selectFolder(access)
    }
    val copyDestinationLauncher = rememberLauncherForActivityResult(
        OpenCopyDestinationTreeGrant()
    ) { access ->
        if (access != null) viewModel.selectCopyDestination(access)
    }
    val deletionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onDeleteRequestResult(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(viewModel) {
        viewModel.onDeletionUiAttached()
        viewModel.initialize()
    }
    LaunchedEffect(uiState.folderAccess?.tree) {
        diagnosticJob?.cancel()
        diagnosticState = MotionPhotoDiagnosticUiState.Idle
    }
    LaunchedEffect(
        uiState.folderAccess?.tree,
        uiState.snapshot?.inspection?.analyzedAtMillis,
        uiState.isAnalyzing,
    ) {
        thumbnailLoader.clearMemory()
    }

    GalleryScreen(
        uiState = uiState,
        onSelectFolder = {
            folderLauncher.launch(uiState.folderAccess?.tree?.value?.let(Uri::parse))
        },
        onUpdate = viewModel::update,
        onCancel = viewModel::cancelAnalysis,
        onSelectCopyDestination = {
            copyDestinationLauncher.launch(
                uiState.copyDestination?.tree?.value?.let(Uri::parse)
            )
        },
        onRequestSelectedMotionCopy = viewModel::requestSelectedMotionPhotoCopy,
        onRequestSelectedCompressionCopy = viewModel::requestSelectedCompressionCopy,
        onRequestSelectedPhotoCopy = viewModel::requestSelectedPhotoCopy,
        onRequestSelectedMotionMove = viewModel::requestSelectedMotionPhotoMove,
        onRequestSelectedCompressionMove = viewModel::requestSelectedCompressionMove,
        onRequestSelectedPhotoMove = viewModel::requestSelectedPhotoMove,
        onCancelCopy = viewModel::cancelCopy,
        onTogglePhotoSelection = viewModel::togglePhotoSelection,
        onSelectVisiblePhotos = viewModel::selectVisiblePhotos,
        onDeselectVisiblePhotos = viewModel::deselectVisiblePhotos,
        onClearPhotoSelection = viewModel::clearPhotoSelection,
        onOpenPhotoViewer = viewModel::openPhotoViewer,
        onUpdateViewerPage = viewModel::updateViewerPage,
        onClosePhotoViewer = viewModel::closePhotoViewer,
        onRequestDeletion = {
            val selection = viewModel.beginDeletion()
            if (selection != null) {
                coroutineScope.launch {
                    try {
                        when (val result = deletionCoordinator.prepare(selection)) {
                            is DeletionPreparationResult.Ready -> {
                                viewModel.acceptPreparedDeletion(result.prepared)
                            }

                            DeletionPreparationResult.StaleOrUnverifiable -> {
                                viewModel.onDeletionStaleOrUnverifiable()
                            }

                            is DeletionPreparationResult.NoResolvableItems -> {
                                viewModel.onNoResolvableDeletionItems(result.summary)
                            }
                        }
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (_: Exception) {
                        viewModel.onDeleteRequestFailed()
                        deletionPreparationFailed = true
                    }
                }
            }
        },
        diagnosticState = diagnosticState,
        onRequestMotionDiagnostic = { photo ->
            if (uiState.allMutatingControlsLocked) return@GalleryScreen
            diagnosticJob?.cancel()
            diagnosticState = MotionPhotoDiagnosticUiState.Loading(photo)
            diagnosticJob = coroutineScope.launch {
                diagnosticState = try {
                    MotionPhotoDiagnosticUiState.Ready(
                        motionPhotoDiagnosticAnalyzer.diagnose(
                            photo,
                            requireNotNull(uiState.folderAccess).tree,
                        )
                    )
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    MotionPhotoDiagnosticUiState.Failed(photo)
                }
            }
        },
        onCopyMotionDiagnostic = {
            if (uiState.allMutatingControlsLocked) return@GalleryScreen
            val ready = diagnosticState as? MotionPhotoDiagnosticUiState.Ready
                ?: return@GalleryScreen
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                as ClipboardManager
            clipboard.setPrimaryClip(
                createSensitiveDiagnosticClip(
                    diagnosticClipLabel,
                    ready.report.toDiagnosticText(),
                )
            )
            diagnosticState = ready.copy(copiedToClipboard = true)
        },
        onCloseMotionDiagnostic = {
            diagnosticJob?.cancel()
            diagnosticJob = null
            diagnosticState = MotionPhotoDiagnosticUiState.Idle
        },
        motionPhotoPlaybackCoordinator = motionPhotoPlaybackCoordinator,
        thumbnailLoader = thumbnailLoader,
        modifier = modifier,
    )

    if (uiState.copyPhase == CopyPhase.AWAITING_CONFIRMATION) {
        uiState.pendingCopyPlan?.let { plan ->
            CopyConfirmationDialog(
                plan = plan,
                onDismiss = viewModel::cancelCopy,
                onConfirm = viewModel::confirmCopy,
            )
        }
    }
    if (uiState.movePhase == MovePhase.AWAITING_CONFIRMATION) {
        uiState.pendingMovePlan?.let { plan ->
            MoveConfirmationDialog(
                plan = plan,
                onDismiss = viewModel::cancelCopy,
                onConfirm = viewModel::confirmMove,
            )
        }
    }
    uiState.copyResult?.let { result ->
        CopyResultDialog(result = result, onDismiss = viewModel::dismissCopyResult)
    }
    uiState.moveResult?.let { result ->
        MoveResultDialog(result = result, onDismiss = viewModel::dismissMoveResult)
    }

    uiState.preparedDeletion?.let { prepared ->
        DeleteConfirmationDialog(
            prepared = prepared,
            isMove = uiState.movePhase == MovePhase.AWAITING_APP_CONFIRMATION,
            onDismiss = {
                viewModel.cancelPreparedDeletion()
            },
            onConfirm = {
                if (!viewModel.beginFinalDeletionValidation(prepared)) {
                    return@DeleteConfirmationDialog
                }
                coroutineScope.launch {
                    try {
                        when (val result = deletionCoordinator.finalize(prepared)) {
                            is DeletionFinalizationResult.Ready -> {
                                val authorization = viewModel.authorizeOsDeleteRequest(
                                    result.finalized
                                ) ?: return@launch
                                val request = IntentSenderRequest.Builder(
                                    deletionCoordinator.createDeleteIntentSender(
                                        result.finalized,
                                        authorization,
                                    )
                                ).build()
                                deletionLauncher.launch(request)
                            }

                            DeletionFinalizationResult.StaleOrUnverifiable -> {
                                viewModel.onDeletionStaleOrUnverifiable()
                            }
                        }
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (_: Exception) {
                        viewModel.onDeleteRequestFailed()
                        deletionPreparationFailed = true
                    }
                }
            },
        )
    }
    if (deletionPreparationFailed) {
        AlertDialog(
            onDismissRequest = { deletionPreparationFailed = false },
            title = { Text(stringResource(R.string.delete_unavailable_title)) },
            text = { Text(stringResource(R.string.delete_unavailable_message)) },
            confirmButton = {
                TextButton(onClick = { deletionPreparationFailed = false }) {
                    Text(stringResource(R.string.close))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    uiState: GalleryUiState,
    onSelectFolder: () -> Unit,
    onUpdate: () -> Unit,
    onCancel: () -> Unit,
    onSelectCopyDestination: () -> Unit,
    onRequestSelectedMotionCopy: (List<String>) -> Unit,
    onRequestSelectedCompressionCopy: (List<String>) -> Unit,
    onRequestSelectedPhotoCopy: (List<String>) -> Unit,
    onRequestSelectedMotionMove: (List<String>) -> Unit,
    onRequestSelectedCompressionMove: (List<String>) -> Unit,
    onRequestSelectedPhotoMove: (List<String>) -> Unit,
    onCancelCopy: () -> Unit,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onSelectVisiblePhotos: (List<PhotoMetadata>) -> Unit,
    onDeselectVisiblePhotos: (Set<String>) -> Unit,
    onClearPhotoSelection: () -> Unit,
    onOpenPhotoViewer: (PhotoViewerOrigin, List<PhotoMetadata>, PhotoMetadata) -> Boolean,
    onUpdateViewerPage: (Int) -> Unit,
    onClosePhotoViewer: () -> Unit,
    onRequestDeletion: () -> Unit,
    diagnosticState: MotionPhotoDiagnosticUiState,
    onRequestMotionDiagnostic: (PhotoMetadata) -> Unit,
    onCopyMotionDiagnostic: () -> Unit,
    onCloseMotionDiagnostic: () -> Unit,
    motionPhotoPlaybackCoordinator: MotionPhotoPlaybackCoordinator,
    thumbnailLoader: PhotoThumbnailLoader,
    modifier: Modifier = Modifier,
) {
    var view by rememberSaveable { mutableStateOf(GalleryView.OVERVIEW) }
    var duplicateCategory by rememberSaveable { mutableStateOf(DuplicateCategory.FILENAME) }
    var motionFilter by rememberSaveable { mutableStateOf(BrowseMotionFilter.ALL) }
    var motionSort by rememberSaveable { mutableStateOf(PhotoSort.NEWEST) }
    var compressionDeviceFilter by rememberSaveable {
        mutableStateOf(BrowseDeviceFilter.NON_CURRENT)
    }
    var compressionResolutionFilter by rememberSaveable {
        mutableStateOf(BrowseResolutionFilter.ALL)
    }
    var compressionSort by rememberSaveable { mutableStateOf(PhotoSort.LARGEST) }
    var compressionThresholdMiB by rememberSaveable { mutableIntStateOf(DEFAULT_THRESHOLD_MIB) }
    var manualMotionFilter by rememberSaveable { mutableStateOf(BrowseMotionFilter.ALL) }
    var manualDeviceFilter by rememberSaveable { mutableStateOf(BrowseDeviceFilter.ALL) }
    var manualSort by rememberSaveable { mutableStateOf(PhotoSort.NEWEST) }
    var duplicatePhotoSort by rememberSaveable { mutableStateOf(PhotoSort.NEWEST) }
    var selectedGroupIndex by rememberSaveable { mutableIntStateOf(0) }
    var detailLimit by rememberSaveable { mutableIntStateOf(INITIAL_DETAIL_LIMIT) }
    val sourceToken = uiState.browseSourceToken()
    var retainedSourceToken by rememberSaveable { mutableStateOf(sourceToken) }
    val motionGridState = rememberLazyGridState()
    val compressionGridState = rememberLazyGridState()
    val manualGridState = rememberLazyGridState()
    val duplicateGroupListState = rememberLazyListState()
    val duplicateDetailGridState = rememberLazyGridState()
    val navigationLocked = uiState.allMutatingControlsLocked || uiState.isAnalyzing
    val coroutineScope = rememberCoroutineScope()

    val browseQuery = when (view) {
        GalleryView.MOTION -> PhotoBrowseQuery(
            sort = motionSort,
            motion = motionFilter,
        )
        GalleryView.COMPRESSION -> PhotoBrowseQuery(
            sort = compressionSort,
            device = compressionDeviceFilter,
            minimumSizeBytes = compressionThresholdMiB * 1024L * 1024L,
            resolution = compressionResolutionFilter,
        )
        GalleryView.MANUAL -> PhotoBrowseQuery(
            sort = manualSort,
            motion = manualMotionFilter,
            device = manualDeviceFilter,
        )
        GalleryView.DUPLICATE_DETAIL -> PhotoBrowseQuery(sort = duplicatePhotoSort)
        else -> PhotoBrowseQuery(sort = PhotoSort.NEWEST)
    }
    val browseRequest = BrowseRequest(
        sourceToken = sourceToken,
        view = view,
        query = browseQuery,
        duplicateCategory = duplicateCategory,
        groupIndex = selectedGroupIndex,
        detailLimit = detailLimit,
    )
    val browseResult by produceState(
        initialValue = BrowseResult(browseRequest, emptyList()),
        key1 = browseRequest,
        key2 = uiState.snapshot,
    ) {
        value = BrowseResult(browseRequest, emptyList())
        val snapshot = uiState.snapshot
        value = BrowseResult(
            request = browseRequest,
            photos = if (snapshot == null) emptyList() else withContext(Dispatchers.Default) {
                val source = when (browseRequest.view) {
                    GalleryView.MOTION,
                    GalleryView.COMPRESSION,
                    GalleryView.MANUAL,
                    -> snapshot.inspection.photos
                    GalleryView.DUPLICATE_DETAIL -> snapshot.duplicates
                        .groups(browseRequest.duplicateCategory)
                        .getOrNull(browseRequest.groupIndex)
                        ?.files
                        .orEmpty()
                    else -> emptyList()
                }
                val browsed = browsePhotos(source, browseRequest.query)
                if (browseRequest.view == GalleryView.DUPLICATE_DETAIL) {
                    browsed.take(browseRequest.detailLimit)
                } else {
                    browsed
                }
            },
        )
    }
    val activePhotos = browseResult.takeIf { it.request == browseRequest }?.photos.orEmpty()
    val viewerReturnView = uiState.viewerSession?.origin?.toGalleryView() ?: GalleryView.OVERVIEW

    val navigateBack = {
        if (!navigationLocked) {
            view = when (view) {
                GalleryView.MOTION_DIAGNOSTIC -> {
                    onCloseMotionDiagnostic()
                    view.backDestination(false, viewerReturnView)
                }
                GalleryView.PHOTO_VIEWER -> {
                    onClosePhotoViewer()
                    viewerReturnView
                }
                else -> view.backDestination(false, viewerReturnView)
            }
        }
    }

    BackHandler(enabled = view != GalleryView.OVERVIEW || navigationLocked) {
        navigateBack()
    }

    LaunchedEffect(sourceToken) {
        if (retainedSourceToken != sourceToken) {
            if (view == GalleryView.MOTION_DIAGNOSTIC) onCloseMotionDiagnostic()
            view = GalleryView.OVERVIEW
            detailLimit = INITIAL_DETAIL_LIMIT
            onClosePhotoViewer()
            motionFilter = BrowseMotionFilter.ALL
            motionSort = PhotoSort.NEWEST
            compressionDeviceFilter = BrowseDeviceFilter.NON_CURRENT
            compressionResolutionFilter = BrowseResolutionFilter.ALL
            compressionSort = PhotoSort.LARGEST
            compressionThresholdMiB = DEFAULT_THRESHOLD_MIB
            manualMotionFilter = BrowseMotionFilter.ALL
            manualDeviceFilter = BrowseDeviceFilter.ALL
            manualSort = PhotoSort.NEWEST
            duplicatePhotoSort = PhotoSort.NEWEST
            duplicateCategory = DuplicateCategory.FILENAME
            motionGridState.scrollToItem(0)
            compressionGridState.scrollToItem(0)
            manualGridState.scrollToItem(0)
            duplicateGroupListState.scrollToItem(0)
            duplicateDetailGridState.scrollToItem(0)
            retainedSourceToken = sourceToken
        }
    }

    LaunchedEffect(view, uiState.viewerSession) {
        if (view == GalleryView.PHOTO_VIEWER && uiState.viewerSession == null) {
            view = GalleryView.OVERVIEW
        }
    }

    val isBrowseGrid = view == GalleryView.MOTION ||
        view == GalleryView.COMPRESSION ||
        view == GalleryView.MANUAL ||
        view == GalleryView.DUPLICATE_DETAIL
    val activePhotoIds = remember(activePhotos) { activePhotos.map(PhotoMetadata::documentId) }
    val activePhotoIdSet = remember(activePhotoIds) { activePhotoIds.toHashSet() }
    val visibleSelectedCount = remember(activePhotoIdSet, uiState.selectedPhotoIds) {
        uiState.selectedPhotoIds.count(activePhotoIdSet::contains)
    }
    val copyEligibleSelectedCount = remember(
        activePhotos,
        uiState.selectedPhotoIds,
        view,
    ) {
        activePhotos.count { photo ->
            photo.documentId in uiState.selectedPhotoIds &&
                (view != GalleryView.MOTION || photo.motionPhotoStatus == MotionPhotoStatus.MOTION)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            if (view != GalleryView.PHOTO_VIEWER) TopAppBar(
                title = {
                    Text(
                        if (uiState.isUpdating) {
                            stringResource(R.string.updating_title)
                        } else {
                            titleFor(view)
                        }
                    )
                },
                actions = {
                    if (view == GalleryView.OVERVIEW && uiState.folderAccess != null) {
                        IconButton(
                            onClick = onUpdate,
                            enabled = !uiState.isAnalyzing && !uiState.allMutatingControlsLocked,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_refresh_24),
                                contentDescription = stringResource(R.string.update_analysis),
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (uiState.isAnalyzing) {
                AnalysisProgressBanner(uiState, onCancel)
            }
            if (uiState.copyPhase == CopyPhase.COPYING) {
                CopyProgressBanner(uiState, onCancelCopy)
            }
            if (uiState.analysisResultOrigin == AnalysisResultOrigin.CACHE_ONLY &&
                uiState.snapshot != null
            ) {
                SafetyNotice(text = stringResource(R.string.cached_result_delete_disabled))
            }
            uiState.deletionOutcome?.let { outcome ->
                DeletionOutcomeBanner(outcome)
            }
            if (uiState.deletionOutcome == DeletionOutcome.NO_SAFE_MEDIASTORE_ITEMS) {
                uiState.deletionResolutionSummary?.let { summary ->
                    DeletionResolutionBanner(summary)
                }
            }
            uiState.copyError?.let { error ->
                SafetyNotice(error.displayName())
            }
            uiState.moveError?.let { error ->
                SafetyNotice(error.displayName())
            }
            if (uiState.selectionLimitReached) {
                SafetyNotice(text = stringResource(R.string.selection_capacity_limit))
            } else if (uiState.deleteSelectionExceedsBatchLimit) {
                SafetyNotice(text = stringResource(R.string.delete_selection_limit))
            }
            GalleryBody(
                uiState = uiState,
                view = view,
                activePhotos = activePhotos,
                duplicateCategory = duplicateCategory,
                motionFilter = motionFilter,
                motionSort = motionSort,
                compressionDeviceFilter = compressionDeviceFilter,
                compressionResolutionFilter = compressionResolutionFilter,
                compressionSort = compressionSort,
                manualMotionFilter = manualMotionFilter,
                manualDeviceFilter = manualDeviceFilter,
                manualSort = manualSort,
                duplicatePhotoSort = duplicatePhotoSort,
                selectedGroupIndex = selectedGroupIndex,
                detailLimit = detailLimit,
                compressionThresholdMiB = compressionThresholdMiB,
                motionGridState = motionGridState,
                compressionGridState = compressionGridState,
                manualGridState = manualGridState,
                duplicateGroupListState = duplicateGroupListState,
                duplicateDetailGridState = duplicateDetailGridState,
                motionPhotoPlaybackCoordinator = motionPhotoPlaybackCoordinator,
                thumbnailLoader = thumbnailLoader,
                onSelectFolder = onSelectFolder,
                onUpdate = onUpdate,
                onOpenMotion = {
                    if (!navigationLocked) view = GalleryView.MOTION
                },
                onOpenManual = {
                    if (!navigationLocked) view = GalleryView.MANUAL
                },
                onOpenCompression = {
                    if (!navigationLocked) view = GalleryView.COMPRESSION
                },
                onOpenDuplicate = { category ->
                    if (!navigationLocked) {
                        duplicateCategory = category
                        selectedGroupIndex = 0
                        detailLimit = INITIAL_DETAIL_LIMIT
                        view = GalleryView.DUPLICATE_GROUPS
                    }
                },
                onChangeDuplicateCategory = { category ->
                    if (!navigationLocked) {
                        duplicateCategory = category
                        selectedGroupIndex = 0
                        detailLimit = INITIAL_DETAIL_LIMIT
                    }
                },
                onOpenGroup = { index ->
                    if (!navigationLocked) {
                        selectedGroupIndex = index
                        detailLimit = INITIAL_DETAIL_LIMIT
                        view = GalleryView.DUPLICATE_DETAIL
                    }
                },
                onShowMore = {
                    if (!navigationLocked) detailLimit += DETAIL_PAGE_SIZE
                },
                onMotionFilterChanged = { filter ->
                    if (!navigationLocked && motionFilter != filter) {
                        motionFilter = filter
                        coroutineScope.launch { motionGridState.scrollToItem(0) }
                    }
                },
                onMotionSortChanged = { sort ->
                    if (!navigationLocked && motionSort != sort) {
                        motionSort = sort
                        coroutineScope.launch { motionGridState.scrollToItem(0) }
                    }
                },
                onCompressionDeviceChanged = { filter ->
                    if (!navigationLocked && compressionDeviceFilter != filter) {
                        compressionDeviceFilter = filter
                        coroutineScope.launch { compressionGridState.scrollToItem(0) }
                    }
                },
                onCompressionResolutionChanged = { filter ->
                    if (!navigationLocked && compressionResolutionFilter != filter) {
                        compressionResolutionFilter = filter
                        coroutineScope.launch { compressionGridState.scrollToItem(0) }
                    }
                },
                onCompressionSortChanged = { sort ->
                    if (!navigationLocked && compressionSort != sort) {
                        compressionSort = sort
                        coroutineScope.launch { compressionGridState.scrollToItem(0) }
                    }
                },
                onCompressionThresholdChanged = {
                    if (!navigationLocked && compressionThresholdMiB != it) {
                        compressionThresholdMiB = it
                        coroutineScope.launch { compressionGridState.scrollToItem(0) }
                    }
                },
                onResetCompressionFilters = {
                    if (!navigationLocked) {
                        compressionDeviceFilter = BrowseDeviceFilter.NON_CURRENT
                        compressionResolutionFilter = BrowseResolutionFilter.ALL
                        compressionThresholdMiB = DEFAULT_THRESHOLD_MIB
                        compressionSort = PhotoSort.LARGEST
                        coroutineScope.launch { compressionGridState.scrollToItem(0) }
                    }
                },
                onManualMotionChanged = { filter ->
                    if (!navigationLocked && manualMotionFilter != filter) {
                        manualMotionFilter = filter
                        coroutineScope.launch { manualGridState.scrollToItem(0) }
                    }
                },
                onManualDeviceChanged = { filter ->
                    if (!navigationLocked && manualDeviceFilter != filter) {
                        manualDeviceFilter = filter
                        coroutineScope.launch { manualGridState.scrollToItem(0) }
                    }
                },
                onManualSortChanged = { sort ->
                    if (!navigationLocked && manualSort != sort) {
                        manualSort = sort
                        coroutineScope.launch { manualGridState.scrollToItem(0) }
                    }
                },
                onResetManualFilters = {
                    if (!navigationLocked) {
                        manualMotionFilter = BrowseMotionFilter.ALL
                        manualDeviceFilter = BrowseDeviceFilter.ALL
                        manualSort = PhotoSort.NEWEST
                        coroutineScope.launch { manualGridState.scrollToItem(0) }
                    }
                },
                onDuplicateSortChanged = { sort ->
                    if (!navigationLocked && duplicatePhotoSort != sort) {
                        duplicatePhotoSort = sort
                        coroutineScope.launch { duplicateDetailGridState.scrollToItem(0) }
                    }
                },
                onOpenPhoto = { photo, origin ->
                    if (!navigationLocked &&
                        onOpenPhotoViewer(origin, activePhotos, photo)
                    ) view = GalleryView.PHOTO_VIEWER
                },
                onTogglePhotoSelection = onTogglePhotoSelection,
                onSelectVisiblePhotos = { onSelectVisiblePhotos(activePhotos) },
                onDeselectVisiblePhotos = { onDeselectVisiblePhotos(activePhotoIdSet) },
                onSelectCopyDestination = onSelectCopyDestination,
                diagnosticState = diagnosticState,
                onRequestMotionDiagnostic = { photo ->
                    if (!navigationLocked) {
                        view = GalleryView.MOTION_DIAGNOSTIC
                        onRequestMotionDiagnostic(photo)
                    }
                },
                onCopyMotionDiagnostic = onCopyMotionDiagnostic,
                onUpdateViewerPage = onUpdateViewerPage,
                controlsEnabled = !uiState.allMutatingControlsLocked && !uiState.isAnalyzing,
                modifier = Modifier.weight(1f),
            )
            if (isBrowseGrid) {
                SelectionTray(
                    selectedCount = uiState.selectedPhotoIds.size,
                    selectedBytes = uiState.selectedPhotoBytes,
                    visibleSelectedCount = visibleSelectedCount,
                    copyEligibleSelectedCount = copyEligibleSelectedCount,
                    destination = uiState.copyDestination,
                    controlsEnabled = uiState.canSelectForDeletion,
                    deleteEnabled = uiState.canDeleteSelection,
                    copySupported = true,
                    onClearAll = onClearPhotoSelection,
                    onSelectDestination = onSelectCopyDestination,
                    onCopyVisibleSelection = {
                        when (view) {
                            GalleryView.MOTION -> onRequestSelectedMotionCopy(activePhotoIds)
                            GalleryView.COMPRESSION ->
                                onRequestSelectedCompressionCopy(activePhotoIds)
                            GalleryView.MANUAL,
                            GalleryView.DUPLICATE_DETAIL,
                            -> onRequestSelectedPhotoCopy(activePhotoIds)
                            else -> Unit
                        }
                    },
                    onMoveVisibleSelection = {
                        when (view) {
                            GalleryView.MOTION -> onRequestSelectedMotionMove(activePhotoIds)
                            GalleryView.COMPRESSION ->
                                onRequestSelectedCompressionMove(activePhotoIds)
                            GalleryView.MANUAL,
                            GalleryView.DUPLICATE_DETAIL,
                            -> onRequestSelectedPhotoMove(activePhotoIds)
                            else -> Unit
                        }
                    },
                    onDeleteSelection = onRequestDeletion,
                )
            }
        }
    }
}

@Composable
private fun GalleryBody(
    uiState: GalleryUiState,
    view: GalleryView,
    activePhotos: List<PhotoMetadata>,
    duplicateCategory: DuplicateCategory,
    motionFilter: BrowseMotionFilter,
    motionSort: PhotoSort,
    compressionDeviceFilter: BrowseDeviceFilter,
    compressionResolutionFilter: BrowseResolutionFilter,
    compressionSort: PhotoSort,
    manualMotionFilter: BrowseMotionFilter,
    manualDeviceFilter: BrowseDeviceFilter,
    manualSort: PhotoSort,
    duplicatePhotoSort: PhotoSort,
    selectedGroupIndex: Int,
    detailLimit: Int,
    compressionThresholdMiB: Int,
    motionGridState: LazyGridState,
    compressionGridState: LazyGridState,
    manualGridState: LazyGridState,
    duplicateGroupListState: LazyListState,
    duplicateDetailGridState: LazyGridState,
    motionPhotoPlaybackCoordinator: MotionPhotoPlaybackCoordinator,
    thumbnailLoader: PhotoThumbnailLoader,
    onSelectFolder: () -> Unit,
    onUpdate: () -> Unit,
    onOpenMotion: () -> Unit,
    onOpenManual: () -> Unit,
    onOpenCompression: () -> Unit,
    onOpenDuplicate: (DuplicateCategory) -> Unit,
    onChangeDuplicateCategory: (DuplicateCategory) -> Unit,
    onOpenGroup: (Int) -> Unit,
    onShowMore: () -> Unit,
    onMotionFilterChanged: (BrowseMotionFilter) -> Unit,
    onMotionSortChanged: (PhotoSort) -> Unit,
    onCompressionDeviceChanged: (BrowseDeviceFilter) -> Unit,
    onCompressionResolutionChanged: (BrowseResolutionFilter) -> Unit,
    onCompressionSortChanged: (PhotoSort) -> Unit,
    onCompressionThresholdChanged: (Int) -> Unit,
    onResetCompressionFilters: () -> Unit,
    onManualMotionChanged: (BrowseMotionFilter) -> Unit,
    onManualDeviceChanged: (BrowseDeviceFilter) -> Unit,
    onManualSortChanged: (PhotoSort) -> Unit,
    onResetManualFilters: () -> Unit,
    onDuplicateSortChanged: (PhotoSort) -> Unit,
    onOpenPhoto: (PhotoMetadata, PhotoViewerOrigin) -> Unit,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onSelectVisiblePhotos: () -> Unit,
    onDeselectVisiblePhotos: () -> Unit,
    onSelectCopyDestination: () -> Unit,
    diagnosticState: MotionPhotoDiagnosticUiState,
    onRequestMotionDiagnostic: (PhotoMetadata) -> Unit,
    onCopyMotionDiagnostic: () -> Unit,
    onUpdateViewerPage: (Int) -> Unit,
    controlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    when {
        uiState.isInitializing -> CenteredMessage(modifier) {
            CircularProgressIndicator()
            Text(stringResource(R.string.loading_cached_analysis))
        }

        uiState.folderAccess == null -> LazyColumn(
            modifier = modifier,
            contentPadding = PaddingValues(24.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            item {
                EmptyStateCard(
                    icon = R.drawable.ic_folder_24,
                    title = stringResource(R.string.folder_not_selected_title),
                    description = stringResource(R.string.folder_not_selected_description),
                ) {
                    uiState.error?.let { ErrorText(it) }
                    Button(onClick = onSelectFolder, enabled = controlsEnabled) {
                        Icon(painterResource(R.drawable.ic_folder_24), contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.select_folder))
                    }
                }
            }
        }

        view == GalleryView.OVERVIEW -> OverviewScreen(
            uiState = uiState,
            onSelectFolder = onSelectFolder,
            onSelectCopyDestination = onSelectCopyDestination,
            onUpdate = onUpdate,
            onOpenMotion = onOpenMotion,
            onOpenManual = onOpenManual,
            onOpenCompression = onOpenCompression,
            onOpenDuplicate = onOpenDuplicate,
            controlsEnabled = controlsEnabled,
            modifier = modifier,
        )

        uiState.snapshot == null -> CenteredMessage(modifier) {
            Text(stringResource(R.string.no_analysis_cache))
            Button(onClick = onUpdate, enabled = controlsEnabled) {
                Text(stringResource(R.string.start_analysis))
            }
        }

        view == GalleryView.MOTION -> MotionPhotoScreen(
            snapshot = uiState.snapshot,
            photos = activePhotos,
            selectedTree = requireNotNull(uiState.folderAccess).tree,
            thumbnailLoader = thumbnailLoader,
            gridState = motionGridState,
            filter = motionFilter,
            sort = motionSort,
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            filtersEnabled = controlsEnabled,
            onTogglePhotoSelection = onTogglePhotoSelection,
            onFilterChanged = onMotionFilterChanged,
            onSortChanged = onMotionSortChanged,
            onSelectVisiblePhotos = onSelectVisiblePhotos,
            onDeselectVisiblePhotos = onDeselectVisiblePhotos,
            onOpenPhoto = { onOpenPhoto(it, PhotoViewerOrigin.MOTION) },
            modifier = modifier,
        )
        view == GalleryView.MOTION_DIAGNOSTIC -> MotionPhotoDiagnosticScreen(
            state = diagnosticState,
            onCopy = onCopyMotionDiagnostic,
            controlsEnabled = controlsEnabled,
            modifier = modifier,
        )
        view == GalleryView.COMPRESSION -> CompressionCandidateScreen(
            snapshot = uiState.snapshot,
            photos = activePhotos,
            selectedTree = requireNotNull(uiState.folderAccess).tree,
            thumbnailLoader = thumbnailLoader,
            gridState = compressionGridState,
            deviceFilter = compressionDeviceFilter,
            resolutionFilter = compressionResolutionFilter,
            sort = compressionSort,
            thresholdMiB = compressionThresholdMiB,
            onDeviceChanged = onCompressionDeviceChanged,
            onResolutionChanged = onCompressionResolutionChanged,
            onSortChanged = onCompressionSortChanged,
            onThresholdChanged = onCompressionThresholdChanged,
            onResetFilters = onResetCompressionFilters,
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            filtersEnabled = controlsEnabled,
            onTogglePhotoSelection = onTogglePhotoSelection,
            onSelectVisiblePhotos = onSelectVisiblePhotos,
            onDeselectVisiblePhotos = onDeselectVisiblePhotos,
            onOpenPhoto = { onOpenPhoto(it, PhotoViewerOrigin.COMPRESSION) },
            modifier = modifier,
        )
        view == GalleryView.MANUAL -> ManualOrganizeScreen(
            photos = activePhotos,
            totalPhotoCount = uiState.snapshot.inspection.photos.size,
            motionFilter = manualMotionFilter,
            deviceFilter = manualDeviceFilter,
            sort = manualSort,
            selectedTree = requireNotNull(uiState.folderAccess).tree,
            thumbnailLoader = thumbnailLoader,
            gridState = manualGridState,
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            controlsEnabled = controlsEnabled,
            onTogglePhotoSelection = onTogglePhotoSelection,
            onMotionChanged = onManualMotionChanged,
            onDeviceChanged = onManualDeviceChanged,
            onSortChanged = onManualSortChanged,
            onResetFilters = onResetManualFilters,
            onSelectVisiblePhotos = onSelectVisiblePhotos,
            onDeselectVisiblePhotos = onDeselectVisiblePhotos,
            onOpenPhoto = { onOpenPhoto(it, PhotoViewerOrigin.MANUAL) },
            modifier = modifier,
        )
        view == GalleryView.PHOTO_VIEWER -> uiState.viewerSession?.let { session ->
            PhotoViewerScreen(
            session = session,
            selectedTree = requireNotNull(uiState.folderAccess).tree,
            thumbnailLoader = thumbnailLoader,
            playbackCoordinator = motionPhotoPlaybackCoordinator,
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            controlsEnabled = controlsEnabled,
            onTogglePhotoSelection = onTogglePhotoSelection,
            onPageSettled = onUpdateViewerPage,
            onRequestMotionDiagnostic = onRequestMotionDiagnostic,
            modifier = modifier,
        )
        }
        view == GalleryView.DUPLICATE_GROUPS -> DuplicateGroupScreen(
            duplicates = uiState.snapshot.duplicates,
            selectedTree = requireNotNull(uiState.folderAccess).tree,
            thumbnailLoader = thumbnailLoader,
            listState = duplicateGroupListState,
            category = duplicateCategory,
            onCategoryChanged = onChangeDuplicateCategory,
            onOpenGroup = onOpenGroup,
            controlsEnabled = controlsEnabled,
            modifier = modifier,
        )

        else -> DuplicateDetailScreen(
            group = uiState.snapshot.duplicates.groups(duplicateCategory)
                .getOrNull(selectedGroupIndex),
            selectedTree = requireNotNull(uiState.folderAccess).tree,
            thumbnailLoader = thumbnailLoader,
            gridState = duplicateDetailGridState,
            visibleFiles = activePhotos,
            sort = duplicatePhotoSort,
            onSortChanged = onDuplicateSortChanged,
            limit = detailLimit,
            onShowMore = onShowMore,
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            controlsEnabled = controlsEnabled,
            onTogglePhotoSelection = onTogglePhotoSelection,
            onSelectVisiblePhotos = onSelectVisiblePhotos,
            onDeselectVisiblePhotos = onDeselectVisiblePhotos,
            onOpenPhoto = { onOpenPhoto(it, PhotoViewerOrigin.DUPLICATE_DETAIL) },
            modifier = modifier,
        )
    }
}

@Composable
private fun OverviewScreen(
    uiState: GalleryUiState,
    onSelectFolder: () -> Unit,
    onSelectCopyDestination: () -> Unit,
    onUpdate: () -> Unit,
    onOpenMotion: () -> Unit,
    onOpenManual: () -> Unit,
    onOpenCompression: () -> Unit,
    onOpenDuplicate: (DuplicateCategory) -> Unit,
    controlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val snapshot = uiState.snapshot
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            CurrentAnalysisStateCard(uiState)
        }
        item {
            SelectedFolderCard(
                folderName = snapshot?.inspection?.folderName ?: uiState.folderAccess?.displayName,
                onSelectFolder = onSelectFolder,
                onUpdate = onUpdate,
                controlsEnabled = controlsEnabled,
                updateEnabled = !uiState.isAnalyzing && controlsEnabled,
            )
        }
        uiState.error?.let { error -> item { StatusCard { ErrorText(error) } } }
        if (uiState.wasCancelled) {
            item { StatusCard { Text(stringResource(R.string.analysis_cancelled)) } }
        }
        if (snapshot == null) {
            item {
                EmptyStateCard(
                    icon = R.drawable.ic_photo_library_24,
                    title = stringResource(R.string.no_analysis_title),
                    description = stringResource(R.string.no_analysis_cache),
                ) {
                    if (!uiState.isAnalyzing) {
                        FilledTonalButton(onClick = onUpdate, enabled = controlsEnabled) {
                            Icon(
                                painterResource(R.drawable.ic_refresh_24),
                                contentDescription = null,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.start_analysis))
                        }
                    }
                }
            }
        } else {
            item {
                SectionHeader(
                    title = stringResource(R.string.overview_section_title),
                    supporting = stringResource(
                        R.string.analyzed_at,
                        formatTimestamp(snapshot.inspection.analyzedAtMillis),
                    ),
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MetricTile(
                        icon = R.drawable.ic_photo_library_24,
                        label = stringResource(R.string.photos_label),
                        value = "%,d".format(Locale.JAPAN, snapshot.inspection.photos.size),
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        icon = R.drawable.ic_storage_24,
                        label = stringResource(R.string.total_capacity_label),
                        value = formatFileSize(snapshot.totalFileBytes),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            item {
                MotionOverviewCard(snapshot, controlsEnabled, onOpenMotion)
            }
            item {
                CompressionOverviewCard(snapshot, controlsEnabled, onOpenCompression)
            }
            item {
                DuplicateOverviewCard(snapshot, controlsEnabled, onOpenDuplicate)
            }
            item {
                FeatureOverviewCard(
                    icon = R.drawable.ic_photo_library_24,
                    title = stringResource(R.string.manual_organize_title),
                    primaryValue = stringResource(
                        R.string.item_count,
                        snapshot.inspection.photos.size,
                    ),
                    lines = listOf(stringResource(R.string.manual_organize_description)),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    enabled = controlsEnabled,
                    onClick = onOpenManual,
                )
            }
            item {
                CopyDestinationOverviewCard(
                    destination = uiState.copyDestination,
                    enabled = controlsEnabled && !uiState.isAnalyzing,
                    onSelect = onSelectCopyDestination,
                )
            }
            if (snapshot.inspection.skipped.total > 0) {
                item {
                    SafetyNotice(
                        stringResource(
                            R.string.skipped_count,
                            snapshot.inspection.skipped.total,
                        )
                    )
                }
            }
            item {
                Text(
                    text = stringResource(R.string.no_automatic_changes_notice),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CopyDestinationOverviewCard(
    destination: CopyDestinationAccess?,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(painterResource(R.drawable.ic_content_copy_24), contentDescription = null)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.copy_destination_label),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    destination?.displayName ?: stringResource(R.string.copy_destination_not_selected),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(R.string.copy_destination_scope_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = onSelect, enabled = enabled) {
                    Text(stringResource(R.string.select_copy_destination))
                }
            }
        }
    }
}

@Composable
private fun CurrentAnalysisStateCard(uiState: GalleryUiState) {
    val (label, supporting, containerColor) = when {
        uiState.movePhase != MovePhase.IDLE -> Triple(
            stringResource(R.string.state_moving),
            stringResource(R.string.state_moving_supporting),
            MaterialTheme.colorScheme.tertiaryContainer,
        )
        uiState.deletionControlsLocked -> Triple(
            stringResource(R.string.state_deletion),
            stringResource(R.string.state_deletion_supporting),
            MaterialTheme.colorScheme.errorContainer,
        )
        uiState.copyPhase == CopyPhase.COPYING -> Triple(
            stringResource(R.string.state_copying),
            stringResource(R.string.state_copying_supporting),
            MaterialTheme.colorScheme.tertiaryContainer,
        )
        uiState.copyPhase == CopyPhase.AWAITING_CONFIRMATION -> Triple(
            stringResource(R.string.state_copy_confirmation),
            stringResource(R.string.state_copy_confirmation_supporting),
            MaterialTheme.colorScheme.secondaryContainer,
        )
        uiState.isAnalyzing -> Triple(
            stringResource(R.string.state_analyzing),
            uiState.progress?.phase?.displayName() ?: stringResource(R.string.analysis_in_progress),
            MaterialTheme.colorScheme.tertiaryContainer,
        )
        uiState.analysisResultOrigin == AnalysisResultOrigin.CACHE_ONLY -> Triple(
            stringResource(R.string.state_cache),
            stringResource(R.string.state_cache_supporting),
            MaterialTheme.colorScheme.secondaryContainer,
        )
        uiState.analysisResultOrigin == AnalysisResultOrigin.CURRENTLY_SCANNED -> Triple(
            stringResource(R.string.state_current),
            stringResource(R.string.state_current_supporting),
            MaterialTheme.colorScheme.primaryContainer,
        )
        else -> Triple(
            stringResource(R.string.state_waiting),
            stringResource(R.string.state_waiting_supporting),
            MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_status_24),
                    contentDescription = null,
                    modifier = Modifier.padding(7.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleMedium)
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, supporting: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        supporting?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MetricTile(
    icon: Int,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MotionOverviewCard(
    snapshot: AnalysisSnapshot,
    enabled: Boolean,
    onOpen: () -> Unit,
) {
    FeatureOverviewCard(
        icon = R.drawable.ic_motion_photo_24,
        title = stringResource(R.string.motion_photo_title),
        primaryValue = stringResource(R.string.item_count, snapshot.motionSummary.count),
        lines = listOf(
            stringResource(R.string.motion_unknown_count, snapshot.motionSummary.unknownCount),
            stringResource(R.string.motion_not_motion_count, snapshot.motionSummary.notMotionCount),
            stringResource(
                R.string.motion_estimated_video_capacity,
                formatFileSize(snapshot.motionSummary.estimatedMotionBytes),
            ),
        ),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        enabled = enabled,
        onClick = onOpen,
    )
}

@Composable
private fun CompressionOverviewCard(
    snapshot: AnalysisSnapshot,
    enabled: Boolean,
    onOpen: () -> Unit,
) {
    FeatureOverviewCard(
        icon = R.drawable.ic_compress_24,
        title = stringResource(R.string.compression_candidate_title),
        primaryValue = stringResource(R.string.item_count, snapshot.defaultCompressionCandidateCount),
        lines = listOf(
            stringResource(
                R.string.candidate_capacity,
                formatFileSize(snapshot.defaultCompressionCandidateBytes),
            ),
            stringResource(R.string.compression_candidate_warning),
        ),
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        enabled = enabled,
        onClick = onOpen,
    )
}

@Composable
private fun DuplicateOverviewCard(
    snapshot: AnalysisSnapshot,
    enabled: Boolean,
    onOpen: (DuplicateCategory) -> Unit,
) {
    val filename = snapshot.duplicates.filenameCandidates.size
    val size = snapshot.duplicates.exactSizeCandidates.size
    val highConfidence = snapshot.duplicates.highConfidenceCandidates.size
    FeatureOverviewCard(
        icon = R.drawable.ic_content_copy_24,
        title = stringResource(R.string.duplicate_overview_title),
        primaryValue = stringResource(
            R.string.group_count,
            snapshot.duplicates.totalCandidateGroupCount(),
        ),
        lines = listOf(
            stringResource(R.string.duplicate_filename_count, filename),
            stringResource(R.string.duplicate_size_count, size),
            stringResource(R.string.duplicate_high_confidence_count, highConfidence),
        ),
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        enabled = enabled,
        onClick = { onOpen(DuplicateCategory.HIGH_CONFIDENCE) },
    )
}

@Composable
private fun FeatureOverviewCard(
    icon: Int,
    title: String,
    primaryValue: String,
    lines: List<String>,
    containerColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(shape = CircleShape, color = containerColor) {
                Icon(
                    painter = painterResource(icon),
                    contentDescription = null,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    primaryValue,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                lines.forEach { line ->
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text("›", style = MaterialTheme.typography.headlineSmall)
        }
    }
}

@Composable
private fun EmptyStateCard(
    icon: Int,
    title: String,
    description: String,
    action: @Composable () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painter = painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            action()
        }
    }
}

@Composable
private fun MotionPhotoScreen(
    snapshot: AnalysisSnapshot,
    photos: List<PhotoMetadata>,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    gridState: LazyGridState,
    filter: BrowseMotionFilter,
    sort: PhotoSort,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    filtersEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onFilterChanged: (BrowseMotionFilter) -> Unit,
    onSortChanged: (PhotoSort) -> Unit,
    onSelectVisiblePhotos: () -> Unit,
    onDeselectVisiblePhotos: () -> Unit,
    onOpenPhoto: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    PhotoGrid(
        photos = photos,
        selectedTree = selectedTree,
        thumbnailLoader = thumbnailLoader,
        selectedPhotoIds = selectedPhotoIds,
        selectionEnabled = selectionEnabled,
        controlsEnabled = filtersEnabled,
        state = gridState,
        onTogglePhotoSelection = onTogglePhotoSelection,
        onOpenPhoto = onOpenPhoto,
        modifier = modifier,
        badge = { it.motionPhotoStatus.displayName() },
        header = {
            item(span = { GridItemSpan(maxLineSpan) }) {
            Column(
                modifier = Modifier.padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SectionHeader(
                    title = stringResource(R.string.motion_photo_title),
                    supporting = stringResource(R.string.motion_diagnostic_list_description),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MotionCountTile(
                        label = stringResource(R.string.motion_status_motion),
                        count = snapshot.motionSummary.count,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    MotionCountTile(
                        label = stringResource(R.string.motion_status_unknown),
                        count = snapshot.motionSummary.unknownCount,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    MotionCountTile(
                        label = stringResource(R.string.motion_status_not_motion),
                        count = snapshot.motionSummary.notMotionCount,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    stringResource(
                        R.string.motion_part_summary,
                        formatFileSize(snapshot.motionSummary.estimatedMotionBytes),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (snapshot.motionSummary.count == 0) {
                    SafetyNotice(stringResource(R.string.motion_copy_waiting_for_confirmation))
                }
                MotionFilterControls(filter, filtersEnabled, onFilterChanged)
                SortControls(sort, filtersEnabled, onSortChanged)
                Text(
                    stringResource(
                        R.string.filter_result_count,
                        photos.size,
                        snapshot.inspection.photos.size,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SelectionScopeControls(
                    visibleCount = photos.size,
                    visibleSelectedCount = photos.count {
                        it.documentId in selectedPhotoIds
                    },
                    enabled = selectionEnabled,
                    onSelectAll = onSelectVisiblePhotos,
                    onDeselectAll = onDeselectVisiblePhotos,
                )
                Text(
                    stringResource(R.string.motion_selection_copy_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            }
            if (photos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { EmptyListText() }
            }
        },
    )
}

@Composable
private fun MotionCountTile(
    label: String,
    count: Int,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier, shape = RoundedCornerShape(16.dp), color = color) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("%,d".format(Locale.JAPAN, count), fontWeight = FontWeight.Bold)
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MotionPhotoDiagnosticScreen(
    state: MotionPhotoDiagnosticUiState,
    onCopy: () -> Unit,
    controlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    when (state) {
        MotionPhotoDiagnosticUiState.Idle -> CenteredMessage(modifier) {
            Text(stringResource(R.string.motion_diagnostic_not_selected))
        }

        is MotionPhotoDiagnosticUiState.Loading -> CenteredMessage(modifier) {
            CircularProgressIndicator()
            Text(stringResource(R.string.motion_diagnostic_loading))
            Text(
                state.photo.displayName,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        is MotionPhotoDiagnosticUiState.Failed -> CenteredMessage(modifier) {
            Icon(
                painterResource(R.drawable.ic_diagnostics_24),
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.error,
            )
            Text(
                stringResource(R.string.motion_diagnostic_failed),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(state.photo.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }

        is MotionPhotoDiagnosticUiState.Ready -> MotionPhotoDiagnosticReport(
            report = state.report,
            copiedToClipboard = state.copiedToClipboard,
            onCopy = onCopy,
            controlsEnabled = controlsEnabled,
            modifier = modifier,
        )
    }
}

@Composable
private fun MotionPhotoDiagnosticReport(
    report: MotionPhotoDiagnostic,
    copiedToClipboard: Boolean,
    onCopy: () -> Unit,
    controlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val evidence = report.currentEvidence
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Surface(
                color = diagnosticStatusColor(report.currentStatus),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        stringResource(R.string.standard_motion_investigation),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(report.currentStatus.displayName(), style = MaterialTheme.typography.headlineSmall)
                    Text(
                        report.currentReason.displayName(),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(R.string.motion_diagnostic_result_notice),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        item {
            DiagnosticSection(stringResource(R.string.motion_diagnostic_basic_section)) {
                DiagnosticLine(stringResource(R.string.file_name), report.displayName)
                DiagnosticLine(stringResource(R.string.document_uri), report.documentUri)
                DiagnosticLine(stringResource(R.string.mime_type), report.mimeType)
                DiagnosticLine(stringResource(R.string.file_size), formatFileSize(report.fileSizeBytes))
                DiagnosticLine(stringResource(R.string.exif_make), report.exifMake.orUnknown())
                DiagnosticLine(stringResource(R.string.exif_model), report.exifModel.orUnknown())
                DiagnosticLine(stringResource(R.string.exif_software), report.exifSoftware.orUnknown())
                DiagnosticLine(
                    stringResource(R.string.exif_interface_readable),
                    yesNo(report.exifInterfaceReadable),
                )
                DiagnosticLine(
                    stringResource(R.string.exif_app1_present),
                    yesNo(report.jpegStructure.exifApp1Present),
                )
                DiagnosticLine(
                    stringResource(R.string.exif_tiff_present),
                    yesNo(report.jpegStructure.exifTiffHeaderPresent),
                )
            }
        }
        item {
            DiagnosticSection(stringResource(R.string.motion_diagnostic_xmp_section)) {
                DiagnosticLine(
                    stringResource(R.string.xmp_presence),
                    yesNo(evidence.xmpPresent),
                )
                DiagnosticLine(
                    stringResource(R.string.xmp_size),
                    evidence.xmpSizeBytes?.let { "$it bytes" }.orUnknown(),
                )
                DiagnosticCollection(
                    stringResource(R.string.xmp_sources),
                    report.xmpSources.map { source ->
                        "${source.source} / ${source.sizeBytes} bytes / " +
                            if (source.selectedForCurrentDetection) {
                                stringResource(R.string.used_for_current_detection)
                            } else {
                                stringResource(R.string.diagnostic_only)
                            }
                    },
                )
                DiagnosticCollection(stringResource(R.string.xmp_namespaces), evidence.namespaces)
                DiagnosticCollection(
                    stringResource(R.string.motion_properties),
                    evidence.relevantProperties,
                )
                DiagnosticLine("MotionPhoto", evidence.motionPhotoValue.orUnknown())
                DiagnosticLine("MotionPhotoVersion", evidence.motionPhotoVersion.orUnknown())
                DiagnosticCollection(
                    stringResource(R.string.legacy_metadata),
                    evidence.legacyProperties,
                )
            }
        }
        item {
            DiagnosticSection(stringResource(R.string.motion_diagnostic_container_section)) {
                DiagnosticLine(
                    stringResource(R.string.primary_format),
                    evidence.primaryFormat.name,
                )
                if (evidence.containerItems.isEmpty()) {
                    DiagnosticLine(stringResource(R.string.container_items), stringResource(R.string.none))
                } else {
                    evidence.containerItems.forEachIndexed { index, item ->
                        DiagnosticLine(
                            "Item ${index + 1}",
                            "${item.semantic} / ${item.mime} / Length=" +
                                "${item.lengthBytes ?: "-"} / Padding=${item.paddingBytes ?: "-"}",
                        )
                    }
                }
                DiagnosticLine(
                    stringResource(R.string.primary_structure),
                    triState(evidence.primaryStructureConfirmed),
                )
                DiagnosticLine(
                    stringResource(R.string.mpvd_box),
                    triState(evidence.motionPhotoVideoDataBoxConfirmed),
                )
                DiagnosticLine(
                    stringResource(R.string.video_isobmff),
                    triState(evidence.videoIsobmffConfirmed),
                )
                DiagnosticLine(
                    stringResource(R.string.video_track),
                    triState(evidence.videoTrackConfirmed),
                )
                DiagnosticLine(
                    stringResource(R.string.estimated_video_offset),
                    evidence.estimatedVideoStartOffset?.toString().orUnknown(),
                )
                DiagnosticLine(
                    stringResource(R.string.estimated_video_length),
                    formatFileSize(evidence.estimatedVideoLengthBytes),
                )
                DiagnosticLine(
                    stringResource(R.string.tail_scan),
                    stringResource(
                        R.string.tail_scan_value,
                        formatFileSize(report.boundedTailScanBytes),
                        report.tailIsobmffOffset?.toString() ?: stringResource(R.string.not_detected),
                    ),
                )
            }
        }
        if (report.alternateJpegApp1Status != null) {
            item {
                DiagnosticSection(stringResource(R.string.motion_diagnostic_alternate_section)) {
                    DiagnosticLine(
                        stringResource(R.string.motion_status),
                        report.alternateJpegApp1Status.displayName(),
                    )
                    DiagnosticLine(
                        stringResource(R.string.detection_reason),
                        report.alternateJpegApp1Reason?.displayName().orUnknown(),
                    )
                    Text(
                        stringResource(R.string.alternate_diagnostic_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item {
            val jpeg = report.jpegStructure
            DiagnosticSection(stringResource(R.string.jpeg_structure_section)) {
                Text(
                    stringResource(
                        R.string.jpeg_scan_summary,
                        yesNo(jpeg.isJpeg),
                        yesNo(jpeg.scanComplete),
                        jpeg.segmentCount,
                        jpeg.omittedSegmentCount,
                    )
                )
                DiagnosticLine(
                    stringResource(R.string.jpeg_eoi_offset),
                    jpeg.eoiOffset?.toString().orUnknown(),
                )
                DiagnosticLine(
                    stringResource(R.string.jpeg_file_length),
                    report.fileSizeBytes?.toString().orUnknown(),
                )
                DiagnosticLine(
                    stringResource(R.string.bytes_after_eoi),
                    jpeg.bytesAfterEoi?.toString().orUnknown(),
                )
                jpeg.issue?.let { DiagnosticLine("scan issue", it) }
                jpeg.segments.take(MAX_UI_DIAGNOSTIC_SEGMENTS).forEach { segment ->
                    HorizontalDivider()
                    Text(
                        stringResource(
                            R.string.jpeg_segment_line,
                            segment.markerName,
                            segment.markerCode,
                            segment.offset,
                            segment.totalLengthBytes,
                            segment.payloadLengthBytes?.toString() ?: "-",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (segment.classifications.isNotEmpty()) {
                        Text(
                            stringResource(
                                R.string.jpeg_segment_classification,
                                segment.classifications.joinToString(),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    segment.prefixHex?.let {
                        DiagnosticLine(stringResource(R.string.prefix_hex), it)
                    }
                    segment.prefixAscii?.let {
                        DiagnosticLine(stringResource(R.string.prefix_ascii), it)
                    }
                }
                if (jpeg.segments.size > MAX_UI_DIAGNOSTIC_SEGMENTS) {
                    Text("表示上限: $MAX_UI_DIAGNOSTIC_SEGMENTS segments")
                }
            }
        }
        item {
            DiagnosticSection(stringResource(R.string.post_eoi_section)) {
                val postEoi = report.jpegStructure.postEoi
                DiagnosticLine(
                    stringResource(R.string.post_eoi_present),
                    yesNo(postEoi != null),
                )
                if (postEoi != null) {
                    Text(
                        stringResource(
                            R.string.post_eoi_summary,
                            postEoi.lengthBytes,
                            postEoi.scannedBytes,
                            yesNo(postEoi.scanTruncated),
                        )
                    )
                    postEoi.prefixHex?.let {
                        DiagnosticLine(stringResource(R.string.prefix_hex), it)
                    }
                    postEoi.prefixAscii?.let {
                        DiagnosticLine(stringResource(R.string.prefix_ascii), it)
                    }
                    DiagnosticCollection(
                        stringResource(R.string.known_signatures),
                        postEoi.signatures,
                    )
                }
            }
        }
        item {
            val provider = report.providerMetadata
            DiagnosticSection(stringResource(R.string.provider_metadata_section)) {
                DiagnosticLine(
                    stringResource(R.string.mediastore_uri_available),
                    yesNo(provider.mediaStoreUriAvailable),
                )
                (provider.documentColumns + provider.mediaStoreColumns).forEach { column ->
                    DiagnosticLine(
                        column.columnName,
                        buildString {
                            append(column.state.name)
                            column.safeSummary?.let { append(" / ").append(it) }
                        },
                    )
                }
                provider.providerXmpStatus?.let { status ->
                    DiagnosticLine(
                        stringResource(R.string.provider_xmp_result),
                        "$status / ${provider.providerXmpReason ?: "UNKNOWN"}",
                    )
                }
            }
        }
        item {
            val related = report.relatedFiles
            DiagnosticSection(stringResource(R.string.related_files_section)) {
                Text(
                    stringResource(
                        R.string.related_scan_summary,
                        related.scannedEntries,
                        yesNo(related.scanLimitReached),
                    )
                )
                related.unavailableReason?.let {
                    DiagnosticLine(stringResource(R.string.unavailable_reason), it)
                }
                related.files.forEach { relatedFile ->
                    Text(
                        stringResource(
                            R.string.related_file_line,
                            relatedFile.displayName,
                            relatedFile.mimeType,
                            formatFileSize(relatedFile.sizeBytes),
                            relatedFile.relations.joinToString(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (related.files.isEmpty() && related.unavailableReason == null) {
                    Text(stringResource(R.string.none))
                }
            }
        }
        item {
            val samsung = report.samsungInvestigation
            DiagnosticSection(stringResource(R.string.samsung_motion_investigation)) {
                Text(
                    stringResource(R.string.samsung_investigation_notice),
                    color = MaterialTheme.colorScheme.tertiary,
                )
                DiagnosticLine(stringResource(R.string.motion_status), samsung.result.name)
                DiagnosticLine(
                    stringResource(R.string.samsung_investigation_reason),
                    samsung.reason.name,
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_evidence_level),
                    samsung.evidenceLevel.name,
                )
                DiagnosticCollection(
                    stringResource(R.string.samsung_observations),
                    samsung.observations,
                )
                val sef = samsung.sefTrailer
                HorizontalDivider()
                DiagnosticLine(
                    stringResource(R.string.samsung_sef_trailer_state),
                    sef.state.name,
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_seft_present),
                    yesNo(sef.seftPresent),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_sefh_present),
                    yesNo(sef.sefhPresent),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_footer_offset),
                    sef.footerOffset?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_directory_offset),
                    sef.directoryOffset?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_directory_version),
                    sef.directoryVersion?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_entry_count),
                    sef.entryCount?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticCollection(
                    stringResource(R.string.samsung_entries),
                    sef.entries.map { entry ->
                        "0x%04X %s / offset=%d / length=%d".format(
                            entry.tagId,
                            entry.recognizedName ?: "UNKNOWN",
                            entry.payloadOffset,
                            entry.payloadLength,
                        )
                    },
                )
                Text(
                    stringResource(R.string.samsung_photo_editor_entry),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                DiagnosticLine(stringResource(R.string.present), yesNo(sef.photoEditor.present))
                DiagnosticLine(
                    stringResource(R.string.samsung_payload_offset),
                    sef.photoEditor.payloadOffset?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_payload_length),
                    sef.photoEditor.payloadLength?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_structured_payload),
                    sef.photoEditor.structuredPayload?.let { value -> yesNo(value) }
                        ?: stringResource(R.string.unknown),
                )
                DiagnosticCollection(
                    stringResource(R.string.samsung_motion_related_keys),
                    sef.photoEditor.motionRelatedKeys,
                )
                Text(
                    stringResource(R.string.samsung_motion_data_entry),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                DiagnosticLine(stringResource(R.string.present), yesNo(sef.motionData.present))
                DiagnosticLine(
                    stringResource(R.string.samsung_payload_offset),
                    sef.motionData.payloadOffset?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_payload_length),
                    sef.motionData.payloadLength?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_safe_prefix),
                    sef.motionData.prefix ?: stringResource(R.string.none),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_motion_data_format),
                    sef.motionData.format.name,
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_video_offset),
                    sef.motionData.video.offset?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_video_length),
                    sef.motionData.video.length?.toString() ?: stringResource(R.string.unknown),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_video_bounds),
                    yesNo(sef.motionData.video.boundsValid),
                )
                DiagnosticLine(
                    stringResource(R.string.samsung_video_structure),
                    buildString {
                        append(sef.motionData.video.signature ?: "UNKNOWN")
                        append(" / ftyp=").append(sef.motionData.video.ftypPresent)
                        append(" / moov=").append(sef.motionData.video.moovPresent)
                        append(" / mdat=").append(sef.motionData.video.mdatPresent)
                        append(" / vide=").append(sef.motionData.video.videoTrackConfirmed)
                        append(" / boxes=").append(sef.motionData.video.inspectedBoxCount)
                    },
                )
                DiagnosticCollection(
                    "Known video sample entries",
                    sef.motionData.video.knownVideoSampleEntries,
                )
                Text(
                    stringResource(R.string.samsung_motion_version_entry),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                DiagnosticLine(stringResource(R.string.present), yesNo(sef.motionVersion.present))
                DiagnosticLine(
                    stringResource(R.string.samsung_version_summary),
                    sef.motionVersion.safeSummary ?: stringResource(R.string.none),
                )
                DiagnosticCollection(
                    stringResource(R.string.samsung_parser_issues),
                    sef.issues,
                )
            }
        }
        if (report.notes.isNotEmpty()) {
            item {
                DiagnosticSection(stringResource(R.string.motion_diagnostic_notes_section)) {
                    report.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        item {
            FilledTonalButton(
                onClick = onCopy,
                enabled = controlsEnabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(painterResource(R.drawable.ic_content_copy_24), contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.copy_diagnostic))
            }
            Text(
                stringResource(R.string.clipboard_privacy_notice),
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (copiedToClipboard) {
                Text(
                    stringResource(R.string.copied_to_clipboard),
                    modifier = Modifier.padding(top = 8.dp),
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun DiagnosticLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DiagnosticCollection(label: String, values: List<String>) {
    DiagnosticLine(label, values.ifEmpty { listOf(stringResource(R.string.none)) }.joinToString("\n"))
}

@Composable
private fun diagnosticStatusColor(status: MotionPhotoStatus): Color = when (status) {
    MotionPhotoStatus.MOTION -> MaterialTheme.colorScheme.primaryContainer
    MotionPhotoStatus.NOT_MOTION -> MaterialTheme.colorScheme.surfaceContainerHigh
    MotionPhotoStatus.UNKNOWN -> MaterialTheme.colorScheme.tertiaryContainer
}

@Composable
private fun CompressionCandidateScreen(
    snapshot: AnalysisSnapshot,
    photos: List<PhotoMetadata>,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    gridState: LazyGridState,
    deviceFilter: BrowseDeviceFilter,
    resolutionFilter: BrowseResolutionFilter,
    sort: PhotoSort,
    thresholdMiB: Int,
    onDeviceChanged: (BrowseDeviceFilter) -> Unit,
    onResolutionChanged: (BrowseResolutionFilter) -> Unit,
    onSortChanged: (PhotoSort) -> Unit,
    onThresholdChanged: (Int) -> Unit,
    onResetFilters: () -> Unit,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    filtersEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onSelectVisiblePhotos: () -> Unit,
    onDeselectVisiblePhotos: () -> Unit,
    onOpenPhoto: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    PhotoGrid(
        photos = photos,
        selectedTree = selectedTree,
        thumbnailLoader = thumbnailLoader,
        selectedPhotoIds = selectedPhotoIds,
        selectionEnabled = selectionEnabled,
        controlsEnabled = filtersEnabled,
        state = gridState,
        onTogglePhotoSelection = onTogglePhotoSelection,
        onOpenPhoto = onOpenPhoto,
        modifier = modifier,
        badge = { stringResource(R.string.compression_candidate_badge) },
        header = {
            item(span = { GridItemSpan(maxLineSpan) }) {
            Column(
                modifier = Modifier.padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.compression_candidate_explanation))
                DeviceFilterControls(deviceFilter, filtersEnabled, onDeviceChanged)
                Text(stringResource(R.string.minimum_size_filter))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(THRESHOLD_CHOICES) { choice ->
                        FilterChip(
                            selected = thresholdMiB == choice,
                            onClick = { onThresholdChanged(choice) },
                            enabled = filtersEnabled,
                            label = { Text("${choice}MiB") },
                        )
                    }
                }
                ResolutionFilterControls(
                    resolutionFilter,
                    filtersEnabled,
                    onResolutionChanged,
                )
                SortControls(sort, filtersEnabled, onSortChanged)
                TextButton(onClick = onResetFilters, enabled = filtersEnabled) {
                    Text(stringResource(R.string.clear_filters))
                }
                Text(
                    stringResource(
                        R.string.filter_result_count,
                        photos.size,
                        snapshot.inspection.photos.size,
                    )
                )
                SelectionScopeControls(
                    visibleCount = photos.size,
                    visibleSelectedCount = photos.count {
                        it.documentId in selectedPhotoIds
                    },
                    enabled = selectionEnabled,
                    onSelectAll = onSelectVisiblePhotos,
                    onDeselectAll = onDeselectVisiblePhotos,
                )
                Text(
                    stringResource(R.string.compression_copy_only_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            }
            if (photos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { EmptyListText() }
            }
        },
    )
}

@Composable
private fun DuplicateGroupScreen(
    duplicates: DuplicateCandidates,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    listState: LazyListState,
    category: DuplicateCategory,
    onCategoryChanged: (DuplicateCategory) -> Unit,
    onOpenGroup: (Int) -> Unit,
    controlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val groups = duplicates.groups(category)
    val totalGroups = duplicates.totalCandidateGroupCount()
    LazyColumn(
        modifier = modifier,
        state = listState,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.duplicate_total_group_count, totalGroups),
                    style = MaterialTheme.typography.titleMedium,
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(DuplicateCategory.entries) { choice ->
                        val count = duplicates.groups(choice).size
                        FilterChip(
                            selected = category == choice,
                            onClick = { onCategoryChanged(choice) },
                            enabled = controlsEnabled,
                            label = {
                                Text(
                                    stringResource(
                                        R.string.duplicate_category_with_count,
                                        choice.shortDisplayName(),
                                        count,
                                    )
                                )
                            },
                        )
                    }
                }
                Text(stringResource(R.string.candidate_group_count, groups.size))
                SafetyNotice(stringResource(R.string.duplicate_candidate_warning))
            }
        }
        if (groups.isEmpty()) {
            item { EmptyListText() }
        } else {
            items(groups.size) { index ->
                val group = groups[index]
                Card(
                    onClick = { onOpenGroup(index) },
                    enabled = controlsEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.candidate_file_count, group.files.size),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 8.dp),
                        ) {
                            items(group.files.take(DUPLICATE_GROUP_THUMBNAIL_LIMIT),
                                key = PhotoMetadata::documentId) { photo ->
                                Column(modifier = Modifier.width(92.dp)) {
                                    PhotoThumbnail(
                                        photo = photo,
                                        selectedTree = selectedTree,
                                        loader = thumbnailLoader,
                                        purpose = ThumbnailPurpose.GRID,
                                        displaySize = DpSize(92.dp, 82.dp),
                                        modifier = Modifier.size(width = 92.dp, height = 82.dp),
                                    )
                                    Text(
                                        photo.displayName,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Text(
                            stringResource(R.string.open_group_detail),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DuplicateDetailScreen(
    group: DuplicateCandidateGroup?,
    visibleFiles: List<PhotoMetadata>,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    gridState: LazyGridState,
    sort: PhotoSort,
    onSortChanged: (PhotoSort) -> Unit,
    limit: Int,
    onShowMore: () -> Unit,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    controlsEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onSelectVisiblePhotos: () -> Unit,
    onDeselectVisiblePhotos: () -> Unit,
    onOpenPhoto: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (group == null) {
        CenteredMessage(modifier) { Text(stringResource(R.string.group_not_found)) }
        return
    }
    PhotoGrid(
        photos = visibleFiles,
        selectedTree = selectedTree,
        thumbnailLoader = thumbnailLoader,
        selectedPhotoIds = selectedPhotoIds,
        selectionEnabled = selectionEnabled,
        controlsEnabled = controlsEnabled,
        state = gridState,
        onTogglePhotoSelection = onTogglePhotoSelection,
        onOpenPhoto = onOpenPhoto,
        modifier = modifier,
        header = {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SafetyNotice(stringResource(R.string.duplicate_candidate_warning))
                    SortControls(sort, controlsEnabled, onSortChanged)
                    Text(
                        text = stringResource(
                            R.string.detail_display_count,
                            visibleFiles.size,
                            group.files.size,
                        ),
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    SelectionScopeControls(
                        visibleCount = visibleFiles.size,
                        visibleSelectedCount = visibleFiles.count {
                            it.documentId in selectedPhotoIds
                        },
                        enabled = selectionEnabled,
                        onSelectAll = onSelectVisiblePhotos,
                        onDeselectAll = onDeselectVisiblePhotos,
                    )
                }
            }
        },
        footer = {
            if (limit < group.files.size) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Button(
                        onClick = onShowMore,
                        enabled = controlsEnabled,
                        modifier = Modifier.padding(16.dp),
                    ) {
                        Text(stringResource(R.string.show_more))
                    }
                }
            }
        },
    )
}

@Composable
private fun ManualOrganizeScreen(
    photos: List<PhotoMetadata>,
    totalPhotoCount: Int,
    motionFilter: BrowseMotionFilter,
    deviceFilter: BrowseDeviceFilter,
    sort: PhotoSort,
    selectedTree: TreeReference,
    thumbnailLoader: PhotoThumbnailLoader,
    gridState: LazyGridState,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    controlsEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onMotionChanged: (BrowseMotionFilter) -> Unit,
    onDeviceChanged: (BrowseDeviceFilter) -> Unit,
    onSortChanged: (PhotoSort) -> Unit,
    onResetFilters: () -> Unit,
    onSelectVisiblePhotos: () -> Unit,
    onDeselectVisiblePhotos: () -> Unit,
    onOpenPhoto: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    PhotoGrid(
        photos = photos,
        selectedTree = selectedTree,
        thumbnailLoader = thumbnailLoader,
        selectedPhotoIds = selectedPhotoIds,
        selectionEnabled = selectionEnabled,
        controlsEnabled = controlsEnabled,
        state = gridState,
        onTogglePhotoSelection = onTogglePhotoSelection,
        onOpenPhoto = onOpenPhoto,
        modifier = modifier,
        header = {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionHeader(
                        title = stringResource(R.string.manual_organize_title),
                        supporting = stringResource(R.string.manual_organize_description),
                    )
                    MotionFilterControls(motionFilter, controlsEnabled, onMotionChanged)
                    DeviceFilterControls(deviceFilter, controlsEnabled, onDeviceChanged)
                    SortControls(sort, controlsEnabled, onSortChanged)
                    TextButton(onClick = onResetFilters, enabled = controlsEnabled) {
                        Text(stringResource(R.string.clear_filters))
                    }
                    Text(
                        stringResource(R.string.filter_result_count, photos.size, totalPhotoCount),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionScopeControls(
                        visibleCount = photos.size,
                        visibleSelectedCount = photos.count {
                            it.documentId in selectedPhotoIds
                        },
                        enabled = selectionEnabled,
                        onSelectAll = onSelectVisiblePhotos,
                        onDeselectAll = onDeselectVisiblePhotos,
                    )
                }
            }
            if (photos.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { EmptyListText() }
            }
        },
    )
}

@Composable
private fun DeleteConfirmationDialog(
    prepared: PreparedPhotoDeletion,
    isMove: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        // Deletion policy A: Back/outside-tap never navigates or mutates transaction state.
        // The user can still abort explicitly with the visible cancel button.
        onDismissRequest = {},
        title = {
            Text(
                stringResource(
                    if (isMove) R.string.move_delete_confirmation_title
                    else R.string.delete_confirmation_title
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        R.string.delete_resolution_count,
                        prepared.selectedCount,
                        prepared.resolvedCount,
                        prepared.unresolvedCount,
                    )
                )
                if (prepared.unresolvedCount > 0) {
                    Text(
                        stringResource(R.string.delete_unresolved_retained),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    prepared.resolutionSummary.unresolvedByStatus.forEach { (status, count) ->
                        Text("${status.name}: $count", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (prepared.resolutionSummary.candidateVolumes.isNotEmpty()) {
                    Text(
                        stringResource(
                            R.string.delete_resolution_volume,
                            prepared.resolutionSummary.candidateVolumes.joinToString(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    stringResource(
                        R.string.delete_resolution_strategy,
                        prepared.resolutionSummary.strategyCounts.entries.joinToString { entry ->
                            "${entry.key.name}:${entry.value}"
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (prepared.resolutionSummary.matchingKeys.isNotEmpty()) {
                    Text(
                        stringResource(
                            R.string.delete_resolution_matching_keys,
                            prepared.resolutionSummary.matchingKeys.joinToString(),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (prepared.resolutionSummary.digestMatchedCount > 0) {
                    Text(
                        stringResource(
                            R.string.delete_digest_revalidated,
                            prepared.resolutionSummary.digestMatchedCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(stringResource(R.string.delete_target_list))
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(
                        items = prepared.photos,
                        key = { photo -> photo.documentUri },
                    ) { photo ->
                        Column {
                            Text(
                                text = photo.displayName,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = photo.relativePath,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Text(
                    stringResource(
                        if (isMove) R.string.move_delete_confirmation_warning
                        else R.string.delete_confirmation_warning
                    )
                )
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(
                    stringResource(
                        if (isMove) R.string.open_os_move_confirmation
                        else R.string.open_os_delete_confirmation
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun MoveConfirmationDialog(
    plan: PhotoMovePlan,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.move_confirmation_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MetadataLine(
                    stringResource(R.string.copy_category_label),
                    plan.copyPlan.category.displayName(),
                )
                MetadataLine(
                    stringResource(R.string.move_target_count),
                    "%,d".format(Locale.JAPAN, plan.copyPlan.photos.size),
                )
                MetadataLine(
                    stringResource(R.string.estimated_total_capacity),
                    formatFileSize(plan.totalBytes),
                )
                MetadataLine(
                    stringResource(R.string.copy_destination_label),
                    plan.copyPlan.destination.displayName ?: stringResource(R.string.unknown),
                )
                Text(
                    stringResource(R.string.move_confirmation_pipeline),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    stringResource(R.string.move_confirmation_safety_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.confirm_move_items, plan.copyPlan.photos.size))
            }
        },
    )
}

@Composable
private fun CopyConfirmationDialog(
    plan: PhotoCopyPlan,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.copy_confirmation_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MetadataLine(
                    stringResource(R.string.copy_category_label),
                    plan.category.displayName(),
                )
                MetadataLine(
                    stringResource(R.string.copy_target_count),
                    "%,d".format(Locale.JAPAN, plan.photos.size),
                )
                MetadataLine(
                    stringResource(R.string.estimated_total_capacity),
                    formatFileSize(plan.totalBytes),
                )
                MetadataLine(
                    stringResource(R.string.copy_destination_label),
                    plan.destination.displayName ?: stringResource(R.string.unknown),
                )
                Text(
                    stringResource(R.string.copy_confirmation_safety_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.confirm_copy_items, plan.photos.size))
            }
        },
    )
}

@Composable
private fun CopyResultDialog(
    result: PhotoCopyResult,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (result.cancelled) {
                    stringResource(R.string.copy_cancelled_title)
                } else {
                    stringResource(R.string.copy_result_title)
                }
            )
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MetadataLine(stringResource(R.string.copy_target_count), result.total.toString())
                MetadataLine(stringResource(R.string.copy_success_count), result.succeeded.toString())
                MetadataLine(stringResource(R.string.copy_failure_count), result.failed.toString())
                MetadataLine(stringResource(R.string.copy_skipped_count), result.skipped.toString())
                MetadataLine(
                    stringResource(R.string.copy_collision_renamed_count),
                    result.collisionRenamed.toString(),
                )
                if (result.issues.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        stringResource(R.string.copy_issue_details),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    result.issues.take(MAX_COPY_RESULT_ISSUES).forEach { issue ->
                        Text(
                            "${issue.displayName}: ${issue.kind.displayName()}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val hidden = result.omittedIssueCount +
                        (result.issues.size - MAX_COPY_RESULT_ISSUES).coerceAtLeast(0)
                    if (hidden > 0) Text(stringResource(R.string.copy_issue_omitted, hidden))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun MoveResultDialog(
    result: PhotoMoveResult,
    onDismiss: () -> Unit,
) {
    val copy = result.copyResult
    val title = when (result.outcome) {
        PhotoMoveOutcome.COMPLETED -> R.string.move_completed_title
        PhotoMoveOutcome.PARTIALLY_COMPLETED -> R.string.move_partially_completed_title
        PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED ->
            R.string.move_originals_retained_title
        PhotoMoveOutcome.COPY_CANCELLED -> R.string.move_cancelled_title
        PhotoMoveOutcome.COPY_FAILED -> R.string.move_failed_title
    }
    val explanation = when (result.outcome) {
        PhotoMoveOutcome.COMPLETED -> R.string.move_completed_message
        PhotoMoveOutcome.PARTIALLY_COMPLETED -> R.string.move_partially_completed_message
        PhotoMoveOutcome.COPIES_CREATED_ORIGINALS_RETAINED ->
            R.string.move_originals_retained_message
        PhotoMoveOutcome.COPY_CANCELLED -> R.string.move_cancelled_message
        PhotoMoveOutcome.COPY_FAILED -> R.string.move_failed_message
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(stringResource(explanation))
                HorizontalDivider()
                MetadataLine(stringResource(R.string.copy_target_count), copy.total.toString())
                MetadataLine(stringResource(R.string.copy_success_count), copy.succeeded.toString())
                MetadataLine(stringResource(R.string.copy_failure_count), copy.failed.toString())
                MetadataLine(stringResource(R.string.copy_skipped_count), copy.skipped.toString())
                MetadataLine(
                    stringResource(R.string.move_delete_candidate_count),
                    result.deletionCandidateCount.toString(),
                )
                MetadataLine(
                    stringResource(R.string.move_retained_source_count),
                    result.retainedSourceCount.toString(),
                )
                if (copy.issues.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        stringResource(R.string.copy_issue_details),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    copy.issues.take(MAX_COPY_RESULT_ISSUES).forEach { issue ->
                        Text(
                            "${issue.displayName}: ${issue.kind.displayName()}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun DeletionOutcomeBanner(outcome: DeletionOutcome) {
    val message = when (outcome) {
        DeletionOutcome.COMPLETED -> stringResource(R.string.delete_completed_refreshing)
        DeletionOutcome.CANCELLED -> stringResource(R.string.delete_cancelled)
        DeletionOutcome.FAILED -> stringResource(R.string.delete_request_failed)
        DeletionOutcome.STALE_REANALYSIS_REQUIRED ->
            stringResource(R.string.delete_stale_reanalysis_required)
        DeletionOutcome.NO_SAFE_MEDIASTORE_ITEMS ->
            stringResource(R.string.delete_no_safe_mediastore_items)
    }
    SafetyNotice(message)
}

@Composable
private fun DeletionResolutionBanner(summary: DeletionResolutionSummary) {
    val reasons = summary.unresolvedByStatus.entries.joinToString { (status, count) ->
        "${status.name}: $count"
    }
    SafetyNotice(
        stringResource(
            R.string.delete_resolution_diagnostic,
            summary.selectedCount,
            summary.resolvedCount,
            summary.unresolvedCount,
            reasons,
        )
    )
}

@Composable
private fun SafetyNotice(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Text(text, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

@Composable
private fun AnalysisProgressBanner(uiState: GalleryUiState, onCancel: () -> Unit) {
    val progress = uiState.progress
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        progress?.phase?.displayName()
                            ?: stringResource(R.string.analysis_in_progress),
                        fontWeight = FontWeight.Bold,
                    )
                    if (progress != null) {
                        Text(
                            if (progress.total == null) {
                                stringResource(
                                    R.string.discovery_progress,
                                    progress.completed,
                                    progress.discoveredPhotos,
                                    progress.skipped,
                                )
                            } else {
                                stringResource(
                                    R.string.analysis_progress_count,
                                    progress.completed,
                                    progress.total,
                                    progress.skipped,
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (progress.phase == AnalysisPhase.ANALYZING_CONTENT) {
                            Text(
                                stringResource(
                                    R.string.incremental_analysis_progress,
                                    progress.reusedPhotos,
                                    progress.deepAnalyzedPhotos,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            }
            val total = progress?.total
            if (total != null && total > 0) {
                LinearProgressIndicator(
                    progress = { (progress.completed.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun CopyProgressBanner(uiState: GalleryUiState, onCancel: () -> Unit) {
    val progress = uiState.copyProgress
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                if (uiState.copyCancellationRequested) {
                    stringResource(
                        if (uiState.movePhase == MovePhase.COPYING) {
                            R.string.move_copy_cancelling
                        } else {
                            R.string.copy_cancelling
                        }
                    )
                } else {
                    stringResource(
                        if (uiState.movePhase == MovePhase.COPYING) {
                            R.string.move_copy_in_progress
                        } else {
                            R.string.copy_in_progress
                        }
                    )
                },
                fontWeight = FontWeight.Bold,
            )
            if (progress != null && progress.total > 0) {
                LinearProgressIndicator(
                    progress = {
                        (progress.completed.toFloat() / progress.total).coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(
                        R.string.copy_progress_summary,
                        progress.completed,
                        progress.total,
                        progress.succeeded,
                        progress.failed,
                        progress.skipped,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            TextButton(
                onClick = onCancel,
                enabled = !uiState.copyCancellationRequested,
            ) {
                Text(
                    stringResource(
                        if (uiState.movePhase == MovePhase.COPYING) {
                            R.string.cancel_move
                        } else {
                            R.string.cancel_copy
                        }
                    )
                )
            }
        }
    }
}

@Composable
private fun SelectedFolderCard(
    folderName: String?,
    onSelectFolder: () -> Unit,
    onUpdate: () -> Unit,
    controlsEnabled: Boolean,
    updateEnabled: Boolean,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                painterResource(R.drawable.ic_folder_24),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.selected_folder_label), style = MaterialTheme.typography.labelLarge)
                Text(
                    text = folderName ?: stringResource(R.string.selected_folder_placeholder),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.selected_tree_scope),
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onSelectFolder, enabled = controlsEnabled) {
                        Text(stringResource(R.string.change_folder))
                    }
                    FilledTonalButton(onClick = onUpdate, enabled = updateEnabled) {
                        Text(stringResource(R.string.update_analysis))
                    }
                }
            }
        }
    }
}

@Composable
private fun MetadataLine(label: String, value: String) {
    Text("$label: $value", style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun StatusCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
private fun ErrorText(error: GalleryError) {
    Text(error.displayName(), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun EmptyListText() {
    Text(
        text = stringResource(R.string.no_candidates),
        modifier = Modifier.padding(16.dp),
    )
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
private fun titleFor(view: GalleryView): String = when (view) {
    GalleryView.OVERVIEW -> stringResource(R.string.inspector_title)
    GalleryView.MANUAL -> stringResource(R.string.manual_organize_title)
    GalleryView.MOTION -> stringResource(R.string.motion_photo_title)
    GalleryView.PHOTO_VIEWER -> stringResource(R.string.photo_detail_title)
    GalleryView.MOTION_DIAGNOSTIC -> stringResource(R.string.motion_diagnostic_title)
    GalleryView.COMPRESSION -> stringResource(R.string.compression_candidate_title)
    GalleryView.DUPLICATE_GROUPS -> stringResource(R.string.duplicate_overview_title)
    GalleryView.DUPLICATE_DETAIL -> stringResource(R.string.duplicate_group_detail)
}

@Composable
private fun DuplicateCategory.displayName(): String = when (this) {
    DuplicateCategory.FILENAME -> stringResource(R.string.filename_candidate_title)
    DuplicateCategory.SIZE -> stringResource(R.string.size_candidate_title)
    DuplicateCategory.HIGH_CONFIDENCE -> stringResource(R.string.high_confidence_candidate_title)
}

@Composable
private fun DuplicateCategory.shortDisplayName(): String = when (this) {
    DuplicateCategory.FILENAME -> stringResource(R.string.duplicate_category_filename)
    DuplicateCategory.SIZE -> stringResource(R.string.duplicate_category_size)
    DuplicateCategory.HIGH_CONFIDENCE -> stringResource(R.string.duplicate_category_high_confidence)
}

@Composable
private fun MotionPhotoStatus.displayName(): String = when (this) {
    MotionPhotoStatus.MOTION -> stringResource(R.string.motion_status_motion)
    MotionPhotoStatus.NOT_MOTION -> stringResource(R.string.motion_status_not_motion)
    MotionPhotoStatus.UNKNOWN -> stringResource(R.string.motion_status_unknown)
}

@Composable
private fun MotionPhotoReason.displayName(): String = when (this) {
    MotionPhotoReason.CONFIRMED_FORMAT_1 -> stringResource(R.string.reason_confirmed_format_1)
    MotionPhotoReason.SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED ->
        stringResource(R.string.reason_samsung_seft_motion_confirmed)
    MotionPhotoReason.DETECTOR_EVIDENCE_CONFLICT ->
        stringResource(R.string.reason_detector_evidence_conflict)
    MotionPhotoReason.NO_MOTION_METADATA_OR_VIDEO ->
        stringResource(R.string.reason_no_motion_metadata_or_video)
    MotionPhotoReason.NO_SUPPORTED_MOTION_STRUCTURE ->
        stringResource(R.string.reason_no_supported_motion_structure)
    MotionPhotoReason.SEFT_STRUCTURE_INVALID ->
        stringResource(R.string.reason_seft_structure_invalid)
    MotionPhotoReason.VIDEO_STRUCTURE_AMBIGUOUS ->
        stringResource(R.string.reason_video_structure_ambiguous)
    MotionPhotoReason.SCAN_INCOMPLETE -> stringResource(R.string.reason_scan_incomplete)
    MotionPhotoReason.UNSUPPORTED_MOTION_FORMAT ->
        stringResource(R.string.reason_unsupported_motion_format)
    MotionPhotoReason.XMP_NOT_FOUND -> stringResource(R.string.reason_xmp_not_found)
    MotionPhotoReason.XMP_INVALID_SIZE -> stringResource(R.string.reason_xmp_invalid_size)
    MotionPhotoReason.XMP_PARSE_ERROR -> stringResource(R.string.reason_xmp_parse_error)
    MotionPhotoReason.MOTION_METADATA_NOT_PRESENT ->
        stringResource(R.string.reason_motion_metadata_not_present)
    MotionPhotoReason.MOTION_DISABLED -> stringResource(R.string.reason_motion_disabled)
    MotionPhotoReason.MOTION_PROPERTY_INVALID ->
        stringResource(R.string.reason_motion_property_invalid)
    MotionPhotoReason.VERSION_MISSING_OR_UNSUPPORTED ->
        stringResource(R.string.reason_version_unsupported)
    MotionPhotoReason.LEGACY_METADATA_ONLY -> stringResource(R.string.reason_legacy_only)
    MotionPhotoReason.CONTAINER_INVALID -> stringResource(R.string.reason_container_invalid)
    MotionPhotoReason.MIME_MISMATCH -> stringResource(R.string.reason_mime_mismatch)
    MotionPhotoReason.FILE_SIZE_UNAVAILABLE -> stringResource(R.string.reason_file_size_unavailable)
    MotionPhotoReason.VIDEO_LENGTH_INVALID -> stringResource(R.string.reason_video_length_invalid)
    MotionPhotoReason.PRIMARY_STRUCTURE_UNCONFIRMED ->
        stringResource(R.string.reason_primary_structure_unconfirmed)
    MotionPhotoReason.VIDEO_ISOBMFF_UNCONFIRMED ->
        stringResource(R.string.reason_video_unconfirmed)
    MotionPhotoReason.VIDEO_TRACK_UNCONFIRMED ->
        stringResource(R.string.reason_video_track_unconfirmed)
    MotionPhotoReason.UNSUPPORTED_FORMAT -> stringResource(R.string.reason_unsupported_format)
    MotionPhotoReason.READ_ERROR -> stringResource(R.string.reason_read_error)
    MotionPhotoReason.NOT_ANALYZED -> stringResource(R.string.reason_not_analyzed)
}

@Composable
private fun yesNo(value: Boolean): String = if (value) {
    stringResource(R.string.yes)
} else {
    stringResource(R.string.no)
}

@Composable
private fun triState(value: Boolean?): String = when (value) {
    true -> stringResource(R.string.confirmed)
    false -> stringResource(R.string.not_confirmed)
    null -> stringResource(R.string.unknown)
}

@Composable
private fun String?.orUnknown(): String = this ?: stringResource(R.string.unknown)

@Composable
private fun DeviceOrigin.displayName(): String = when (this) {
    DeviceOrigin.CURRENT_DEVICE -> stringResource(R.string.current_device)
    DeviceOrigin.OTHER_DEVICE -> stringResource(R.string.other_device)
    DeviceOrigin.UNKNOWN -> stringResource(R.string.unknown)
}

@Composable
private fun GalleryError.displayName(): String = when (this) {
    GalleryError.ACCESS_LOST -> stringResource(R.string.folder_access_lost)
    GalleryError.SCAN_FAILED -> stringResource(R.string.folder_inspection_failed)
    GalleryError.CACHE_FAILED -> stringResource(R.string.cache_load_failed)
    GalleryError.LOCAL_FOLDER_REQUIRED -> stringResource(R.string.local_folder_required)
}

@Composable
private fun CopyError.displayName(): String = when (this) {
    CopyError.DESTINATION_OVERLAPS_SOURCE ->
        stringResource(R.string.copy_error_destination_overlap)
    CopyError.DESTINATION_ACCESS_FAILED ->
        stringResource(R.string.copy_error_destination_access)
    CopyError.DESTINATION_NOT_SELECTED ->
        stringResource(R.string.copy_error_destination_missing)
    CopyError.NO_ELIGIBLE_PHOTOS -> stringResource(R.string.copy_error_no_targets)
    CopyError.COPY_FAILED -> stringResource(R.string.copy_error_failed)
}

@Composable
private fun MoveError.displayName(): String = when (this) {
    MoveError.DESTINATION_NOT_SELECTED -> stringResource(R.string.move_error_destination_missing)
    MoveError.NO_ELIGIBLE_PHOTOS -> stringResource(R.string.move_error_no_targets)
    MoveError.TOO_MANY_PHOTOS -> stringResource(R.string.move_error_too_many)
    MoveError.PREPARATION_FAILED -> stringResource(R.string.move_error_preparation_failed)
}

@Composable
private fun PhotoCopyCategory.displayName(): String = when (this) {
    PhotoCopyCategory.MOTION_PHOTO -> stringResource(R.string.motion_photo_title)
    PhotoCopyCategory.COMPRESSION_CANDIDATE ->
        stringResource(R.string.compression_candidate_title)
    PhotoCopyCategory.SELECTED_PHOTOS -> stringResource(R.string.selected_photos_copy_title)
}

@Composable
private fun CopyIssueKind.displayName(): String = when (this) {
    CopyIssueKind.SOURCE_DESTINATION_RELATION_UNSAFE ->
        stringResource(R.string.copy_issue_tree_relation)
    CopyIssueKind.SOURCE_CHANGED -> stringResource(R.string.copy_issue_source_changed)
    CopyIssueKind.SOURCE_READ_FAILED -> stringResource(R.string.copy_issue_source_read)
    CopyIssueKind.DESTINATION_LIST_FAILED -> stringResource(R.string.copy_issue_destination_list)
    CopyIssueKind.DESTINATION_CREATE_FAILED -> stringResource(R.string.copy_issue_create)
    CopyIssueKind.DESTINATION_WRITE_FAILED -> stringResource(R.string.copy_issue_write)
    CopyIssueKind.NAME_COLLISION_EXHAUSTED -> stringResource(R.string.copy_issue_collision)
    CopyIssueKind.SIZE_MISMATCH -> stringResource(R.string.copy_issue_size)
    CopyIssueKind.HASH_MISMATCH -> stringResource(R.string.copy_issue_hash)
    CopyIssueKind.VERIFICATION_FAILED -> stringResource(R.string.copy_issue_verify)
    CopyIssueKind.INCOMPLETE_CLEANUP_FAILED -> stringResource(R.string.copy_issue_cleanup)
}

@Composable
private fun AnalysisPhase.displayName(): String = when (this) {
    AnalysisPhase.LOADING_CACHE -> stringResource(R.string.phase_loading_cache)
    AnalysisPhase.DISCOVERING -> stringResource(R.string.phase_discovering)
    AnalysisPhase.ANALYZING_CONTENT -> stringResource(R.string.phase_analyzing)
    AnalysisPhase.CLASSIFYING -> stringResource(R.string.phase_classifying)
    AnalysisPhase.SAVING_CACHE -> stringResource(R.string.phase_saving)
}

internal fun formatFileSize(sizeBytes: Long?): String {
    if (sizeBytes == null) return "サイズ不明"
    if (sizeBytes < 1_024L) return "%,d B".format(Locale.JAPAN, sizeBytes)
    val kib = sizeBytes / 1_024.0
    if (kib < 1_024.0) return "%.1f KiB".format(Locale.JAPAN, kib)
    val mib = kib / 1_024.0
    if (mib < 1_024.0) return "%.1f MiB".format(Locale.JAPAN, mib)
    return "%.1f GiB".format(Locale.JAPAN, mib / 1_024.0)
}

private fun formatResolution(photo: PhotoMetadata): String =
    if (photo.width == null || photo.height == null) "不明" else "${photo.width} × ${photo.height}"

private fun formatTimestamp(timestamp: Long): String {
    if (timestamp <= 0L) return "不明"
    return TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))
}

internal fun GalleryUiState.browseSourceToken(): String = buildString {
    append(folderAccess?.tree?.value.orEmpty())
    append('|')
    append(snapshot?.inspection?.analyzedAtMillis ?: -1L)
    append('|')
    append(snapshot?.inspection?.photos?.size ?: -1)
    append('|')
    append(snapshot?.totalFileBytes ?: -1L)
}

private fun DuplicateCandidates.groups(category: DuplicateCategory) = when (category) {
    DuplicateCategory.FILENAME -> filenameCandidates
    DuplicateCategory.SIZE -> exactSizeCandidates
    DuplicateCategory.HIGH_CONFIDENCE -> highConfidenceCandidates
}

internal fun DuplicateCandidates.totalCandidateGroupCount(): Int =
    filenameCandidates.size + exactSizeCandidates.size + highConfidenceCandidates.size

private fun PhotoViewerOrigin.toGalleryView(): GalleryView = when (this) {
    PhotoViewerOrigin.MOTION -> GalleryView.MOTION
    PhotoViewerOrigin.COMPRESSION -> GalleryView.COMPRESSION
    PhotoViewerOrigin.MANUAL -> GalleryView.MANUAL
    PhotoViewerOrigin.DUPLICATE_DETAIL -> GalleryView.DUPLICATE_DETAIL
}

private data class BrowseRequest(
    val sourceToken: String,
    val view: GalleryView,
    val query: PhotoBrowseQuery,
    val duplicateCategory: DuplicateCategory,
    val groupIndex: Int,
    val detailLimit: Int,
)

private data class BrowseResult(
    val request: BrowseRequest,
    val photos: List<PhotoMetadata>,
)

private enum class DuplicateCategory {
    FILENAME,
    SIZE,
    HIGH_CONFIDENCE,
}

private val THRESHOLD_CHOICES = listOf(5, 10, 25, 50)
private val TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private const val DEFAULT_THRESHOLD_MIB = 10
private const val MAX_COPY_RESULT_ISSUES = 10
private const val INITIAL_DETAIL_LIMIT = 200
private const val DETAIL_PAGE_SIZE = 200
private const val MAX_UI_DIAGNOSTIC_SEGMENTS = 80
private const val DUPLICATE_GROUP_THUMBNAIL_LIMIT = 4
