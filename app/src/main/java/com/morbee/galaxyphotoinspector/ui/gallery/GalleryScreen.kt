package com.morbee.galaxyphotoinspector.ui.gallery

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.data.deletion.DeletionFinalizationResult
import com.morbee.galaxyphotoinspector.data.deletion.DeletionPreparationResult
import com.morbee.galaxyphotoinspector.data.deletion.PhotoDeletionCoordinator
import com.morbee.galaxyphotoinspector.data.deletion.PreparedPhotoDeletion
import com.morbee.galaxyphotoinspector.data.saf.OpenDocumentTreeGrant
import com.morbee.galaxyphotoinspector.domain.model.AnalysisPhase
import com.morbee.galaxyphotoinspector.domain.model.AnalysisSnapshot
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidateGroup
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun GalleryRoute(
    viewModel: GalleryViewModel,
    deletionCoordinator: PhotoDeletionCoordinator,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    var preparedDeletion by remember { mutableStateOf<PreparedPhotoDeletion?>(null) }
    var deletionPreparationFailed by remember { mutableStateOf(false) }
    val folderLauncher = rememberLauncherForActivityResult(OpenDocumentTreeGrant()) { access ->
        if (access != null) viewModel.selectFolder(access)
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

    GalleryScreen(
        uiState = uiState,
        onSelectFolder = {
            folderLauncher.launch(uiState.folderAccess?.tree?.value?.let(Uri::parse))
        },
        onUpdate = viewModel::update,
        onCancel = viewModel::cancelAnalysis,
        onTogglePhotoSelection = viewModel::togglePhotoSelection,
        onClearPhotoSelection = viewModel::clearPhotoSelection,
        onRequestDeletion = {
            val selection = viewModel.beginDeletion()
            if (selection != null) {
                coroutineScope.launch {
                    try {
                        when (val result = deletionCoordinator.prepare(selection)) {
                            is DeletionPreparationResult.Ready -> {
                                if (viewModel.acceptPreparedDeletion(result.prepared)) {
                                    preparedDeletion = result.prepared
                                }
                            }

                            DeletionPreparationResult.StaleOrUnverifiable -> {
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
            }
        },
        modifier = modifier,
    )

    preparedDeletion?.let { prepared ->
        DeleteConfirmationDialog(
            prepared = prepared,
            onDismiss = {
                preparedDeletion = null
                viewModel.cancelPreparedDeletion()
            },
            onConfirm = {
                if (!viewModel.beginFinalDeletionValidation(prepared)) {
                    preparedDeletion = null
                    return@DeleteConfirmationDialog
                }
                preparedDeletion = null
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
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    onClearPhotoSelection: () -> Unit,
    onRequestDeletion: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var view by rememberSaveable { mutableStateOf(GalleryView.OVERVIEW) }
    var duplicateCategory by rememberSaveable { mutableStateOf(DuplicateCategory.FILENAME) }
    var selectedGroupIndex by rememberSaveable { mutableIntStateOf(0) }
    var detailLimit by rememberSaveable { mutableIntStateOf(INITIAL_DETAIL_LIMIT) }

    LaunchedEffect(uiState.folderAccess?.tree, uiState.snapshot) {
        view = GalleryView.OVERVIEW
        detailLimit = INITIAL_DETAIL_LIMIT
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (uiState.isUpdating) {
                            stringResource(R.string.updating_title)
                        } else {
                            titleFor(view, duplicateCategory)
                        }
                    )
                },
                navigationIcon = {
                    if (view != GalleryView.OVERVIEW) {
                        TextButton(onClick = {
                            view = if (view == GalleryView.DUPLICATE_DETAIL) {
                                GalleryView.DUPLICATE_GROUPS
                            } else {
                                GalleryView.OVERVIEW
                            }
                        }) {
                            Text(stringResource(R.string.back))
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
            if (uiState.selectedPhotoIds.isNotEmpty()) {
                SelectionActionBar(
                    selectedCount = uiState.selectedPhotoIds.size,
                    enabled = uiState.canSelectForDeletion,
                    isPreparing = uiState.deletionControlsLocked,
                    onClear = onClearPhotoSelection,
                    onDelete = onRequestDeletion,
                )
            }
            if (uiState.analysisResultOrigin == AnalysisResultOrigin.CACHE_ONLY &&
                uiState.snapshot != null
            ) {
                SafetyNotice(text = stringResource(R.string.cached_result_delete_disabled))
            }
            uiState.deletionOutcome?.let { outcome ->
                DeletionOutcomeBanner(outcome)
            }
            if (uiState.selectionLimitReached) {
                SafetyNotice(text = stringResource(R.string.delete_selection_limit))
            }
            GalleryBody(
                uiState = uiState,
                view = view,
                duplicateCategory = duplicateCategory,
                selectedGroupIndex = selectedGroupIndex,
                detailLimit = detailLimit,
                onSelectFolder = onSelectFolder,
                onUpdate = onUpdate,
                onOpenMotion = { view = GalleryView.MOTION },
                onOpenCompression = { view = GalleryView.COMPRESSION },
                onOpenDuplicate = { category ->
                    duplicateCategory = category
                    view = GalleryView.DUPLICATE_GROUPS
                },
                onOpenGroup = { index ->
                    selectedGroupIndex = index
                    detailLimit = INITIAL_DETAIL_LIMIT
                    view = GalleryView.DUPLICATE_DETAIL
                },
                onShowMore = { detailLimit += DETAIL_PAGE_SIZE },
                onTogglePhotoSelection = onTogglePhotoSelection,
                controlsEnabled = !uiState.deletionControlsLocked,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun GalleryBody(
    uiState: GalleryUiState,
    view: GalleryView,
    duplicateCategory: DuplicateCategory,
    selectedGroupIndex: Int,
    detailLimit: Int,
    onSelectFolder: () -> Unit,
    onUpdate: () -> Unit,
    onOpenMotion: () -> Unit,
    onOpenCompression: () -> Unit,
    onOpenDuplicate: (DuplicateCategory) -> Unit,
    onOpenGroup: (Int) -> Unit,
    onShowMore: () -> Unit,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    controlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    when {
        uiState.isInitializing -> CenteredMessage(modifier) {
            CircularProgressIndicator()
            Text(stringResource(R.string.loading_cached_analysis))
        }

        uiState.folderAccess == null -> CenteredMessage(modifier) {
            Text(
                text = stringResource(R.string.folder_not_selected_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(stringResource(R.string.folder_not_selected_description))
            uiState.error?.let { ErrorText(it) }
            Button(onClick = onSelectFolder, enabled = controlsEnabled) {
                Text(stringResource(R.string.select_folder))
            }
        }

        view == GalleryView.OVERVIEW -> OverviewScreen(
            uiState = uiState,
            onSelectFolder = onSelectFolder,
            onUpdate = onUpdate,
            onOpenMotion = onOpenMotion,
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
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            filtersEnabled = controlsEnabled,
            onTogglePhotoSelection = onTogglePhotoSelection,
            modifier = modifier,
        )
        view == GalleryView.COMPRESSION -> CompressionCandidateScreen(
            snapshot = uiState.snapshot,
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            filtersEnabled = controlsEnabled,
            onTogglePhotoSelection = onTogglePhotoSelection,
            modifier = modifier,
        )
        view == GalleryView.DUPLICATE_GROUPS -> DuplicateGroupScreen(
            groups = uiState.snapshot.duplicates.groups(duplicateCategory),
            onOpenGroup = onOpenGroup,
            modifier = modifier,
        )

        else -> DuplicateDetailScreen(
            group = uiState.snapshot.duplicates.groups(duplicateCategory)
                .getOrNull(selectedGroupIndex),
            limit = detailLimit,
            onShowMore = onShowMore,
            selectedPhotoIds = uiState.selectedPhotoIds,
            selectionEnabled = uiState.canSelectForDeletion,
            onTogglePhotoSelection = onTogglePhotoSelection,
            modifier = modifier,
        )
    }
}

@Composable
private fun OverviewScreen(
    uiState: GalleryUiState,
    onSelectFolder: () -> Unit,
    onUpdate: () -> Unit,
    onOpenMotion: () -> Unit,
    onOpenCompression: () -> Unit,
    onOpenDuplicate: (DuplicateCategory) -> Unit,
    controlsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val snapshot = uiState.snapshot
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SelectedFolderCard(
                folderName = snapshot?.inspection?.folderName ?: uiState.folderAccess?.displayName,
                canWrite = uiState.folderAccess?.canWrite == true,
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
                StatusCard {
                    Text(stringResource(R.string.no_analysis_cache))
                    if (!uiState.isAnalyzing) {
                        Button(onClick = onUpdate, enabled = controlsEnabled) {
                            Text(stringResource(R.string.start_analysis))
                        }
                    }
                }
            }
        } else {
            item { AnalysisSummaryCard(snapshot) }
            item { MotionSummaryCard(snapshot, onOpenMotion) }
            item { CompressionSummaryCard(snapshot, onOpenCompression) }
            item {
                DuplicateSummaryCard(
                    category = DuplicateCategory.FILENAME,
                    count = snapshot.duplicates.filenameCandidates.size,
                    onOpen = onOpenDuplicate,
                )
            }
            item {
                DuplicateSummaryCard(
                    category = DuplicateCategory.SIZE,
                    count = snapshot.duplicates.exactSizeCandidates.size,
                    onOpen = onOpenDuplicate,
                )
            }
            item {
                DuplicateSummaryCard(
                    category = DuplicateCategory.HIGH_CONFIDENCE,
                    count = snapshot.duplicates.highConfidenceCandidates.size,
                    onOpen = onOpenDuplicate,
                )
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
private fun MotionPhotoScreen(
    snapshot: AnalysisSnapshot,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    filtersEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    var motionOnly by rememberSaveable { mutableStateOf(true) }
    val photos by produceState(
        initialValue = emptyList(),
        key1 = snapshot,
        key2 = motionOnly,
    ) {
        value = withContext(Dispatchers.Default) {
            if (motionOnly) {
                snapshot.inspection.photos.filter {
                    it.motionPhotoStatus == MotionPhotoStatus.MOTION
                }
            } else {
                snapshot.inspection.photos
            }
        }
    }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(
                        R.string.motion_summary_line,
                        snapshot.motionSummary.count,
                        formatFileSize(snapshot.motionSummary.totalFileBytes),
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(
                        R.string.motion_part_summary,
                        formatFileSize(snapshot.motionSummary.estimatedMotionBytes),
                    )
                )
                FilterChip(
                    selected = motionOnly,
                    onClick = { motionOnly = !motionOnly },
                    enabled = filtersEnabled,
                    label = { Text(stringResource(R.string.motion_only_filter)) },
                )
            }
        }
        if (photos.isEmpty()) {
            item { EmptyListText() }
        } else {
            items(photos, key = PhotoMetadata::documentId) { photo ->
                MotionPhotoCard(
                    photo = photo,
                    selected = photo.documentId in selectedPhotoIds,
                    selectionEnabled = selectionEnabled,
                    onTogglePhotoSelection = onTogglePhotoSelection,
                )
            }
        }
    }
}

@Composable
private fun CompressionCandidateScreen(
    snapshot: AnalysisSnapshot,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    filtersEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    var includeOther by rememberSaveable { mutableStateOf(true) }
    var includeUnknown by rememberSaveable { mutableStateOf(true) }
    var thresholdMiB by rememberSaveable { mutableIntStateOf(DEFAULT_THRESHOLD_MIB) }
    val filter = CompressionFilter(includeOther, includeUnknown, thresholdMiB)
    val photos by produceState<List<PhotoMetadata>>(
        initialValue = emptyList(),
        key1 = snapshot,
        key2 = filter,
    ) {
        value = withContext(Dispatchers.Default) {
            val threshold = thresholdMiB * 1024L * 1024L
            snapshot.inspection.photos.asSequence()
                .filter { (it.sizeBytes ?: -1L) >= threshold }
                .filter {
                    (includeOther && it.deviceOrigin == DeviceOrigin.OTHER_DEVICE) ||
                        (includeUnknown && it.deviceOrigin == DeviceOrigin.UNKNOWN)
                }
                .sortedByDescending { it.sizeBytes ?: -1L }
                .toList()
        }
    }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.compression_candidate_explanation))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = includeOther,
                        onClick = { includeOther = !includeOther },
                        enabled = filtersEnabled,
                        label = { Text(stringResource(R.string.other_device_filter)) },
                    )
                    FilterChip(
                        selected = includeUnknown,
                        onClick = { includeUnknown = !includeUnknown },
                        enabled = filtersEnabled,
                        label = { Text(stringResource(R.string.no_exif_device_filter)) },
                    )
                }
                Text(stringResource(R.string.minimum_size_filter))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    THRESHOLD_CHOICES.forEach { choice ->
                        FilterChip(
                            selected = thresholdMiB == choice,
                            onClick = { thresholdMiB = choice },
                            enabled = filtersEnabled,
                            label = { Text("${choice}MiB") },
                        )
                    }
                }
                Text(stringResource(R.string.candidate_file_count, photos.size))
            }
        }
        if (photos.isEmpty()) {
            item { EmptyListText() }
        } else {
            items(photos, key = PhotoMetadata::documentId) { photo ->
                CompressionCandidateCard(
                    photo = photo,
                    selected = photo.documentId in selectedPhotoIds,
                    selectionEnabled = selectionEnabled,
                    onTogglePhotoSelection = onTogglePhotoSelection,
                )
            }
        }
    }
}

@Composable
private fun DuplicateGroupScreen(
    groups: List<DuplicateCandidateGroup>,
    onOpenGroup: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(
                text = stringResource(R.string.candidate_group_count, groups.size),
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (groups.isEmpty()) {
            item { EmptyListText() }
        } else {
            items(groups.size) { index ->
                val group = groups[index]
                Card(
                    onClick = { onOpenGroup(index) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.candidate_file_count, group.files.size),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            group.files.firstOrNull()?.displayName.orEmpty(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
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
    limit: Int,
    onShowMore: () -> Unit,
    selectedPhotoIds: Set<String>,
    selectionEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (group == null) {
        CenteredMessage(modifier) { Text(stringResource(R.string.group_not_found)) }
        return
    }
    val visibleFiles = remember(group, limit) { group.files.take(limit) }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(
                text = stringResource(
                    R.string.detail_display_count,
                    visibleFiles.size,
                    group.files.size,
                ),
                modifier = Modifier.padding(16.dp),
            )
        }
        items(visibleFiles, key = PhotoMetadata::documentId) { photo ->
            BasicPhotoCard(
                photo = photo,
                selected = photo.documentId in selectedPhotoIds,
                selectionEnabled = selectionEnabled,
                onTogglePhotoSelection = onTogglePhotoSelection,
            )
        }
        if (visibleFiles.size < group.files.size) {
            item {
                Button(
                    onClick = onShowMore,
                    modifier = Modifier.padding(16.dp),
                ) {
                    Text(stringResource(R.string.show_more))
                }
            }
        }
    }
}

@Composable
private fun DeleteConfirmationDialog(
    prepared: PreparedPhotoDeletion,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_confirmation_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.delete_confirmation_count, prepared.selectedCount))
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
                Text(stringResource(R.string.delete_confirmation_warning))
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(R.string.open_os_delete_confirmation))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun SelectionActionBar(
    selectedCount: Int,
    enabled: Boolean,
    isPreparing: Boolean,
    onClear: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.selected_photo_count, selectedCount),
                modifier = Modifier.weight(1f),
                fontWeight = FontWeight.Bold,
            )
            TextButton(onClick = onClear, enabled = enabled) {
                Text(stringResource(R.string.clear_selection))
            }
            Button(onClick = onDelete, enabled = enabled) {
                Text(
                    if (isPreparing) {
                        stringResource(R.string.preparing_delete_request)
                    } else {
                        stringResource(R.string.delete_selected_photos)
                    }
                )
            }
        }
    }
}

@Composable
private fun DeletionOutcomeBanner(outcome: DeletionOutcome) {
    val message = when (outcome) {
        DeletionOutcome.COMPLETED -> stringResource(R.string.delete_completed_refreshing)
        DeletionOutcome.CANCELLED -> stringResource(R.string.delete_cancelled)
        DeletionOutcome.FAILED -> stringResource(R.string.delete_request_failed)
        DeletionOutcome.STALE_REANALYSIS_REQUIRED ->
            stringResource(R.string.delete_stale_reanalysis_required)
    }
    SafetyNotice(message)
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
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator()
            Column(modifier = Modifier.weight(1f)) {
                Text(progress?.phase?.displayName() ?: stringResource(R.string.analysis_in_progress))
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
                }
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun SelectedFolderCard(
    folderName: String?,
    canWrite: Boolean,
    onSelectFolder: () -> Unit,
    onUpdate: () -> Unit,
    controlsEnabled: Boolean,
    updateEnabled: Boolean,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(
                    R.string.current_folder,
                    folderName ?: stringResource(R.string.selected_folder_placeholder),
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.selected_tree_scope))
            Text(
                if (canWrite) {
                    stringResource(R.string.write_grant_available)
                } else {
                    stringResource(R.string.write_grant_unavailable)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                modifier = Modifier.align(Alignment.End),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = onSelectFolder, enabled = controlsEnabled) {
                    Text(stringResource(R.string.change_folder))
                }
                Button(onClick = onUpdate, enabled = updateEnabled) {
                    Text(stringResource(R.string.update_analysis))
                }
            }
        }
    }
}

@Composable
private fun AnalysisSummaryCard(snapshot: AnalysisSnapshot) = StatusCard {
    Text(
        stringResource(R.string.analysis_result_title),
        style = MaterialTheme.typography.titleLarge,
    )
    Text(stringResource(R.string.metadata_photo_count, snapshot.inspection.photos.size))
    Text(stringResource(R.string.analyzed_at, formatTimestamp(snapshot.inspection.analyzedAtMillis)))
    Text(stringResource(R.string.skipped_count, snapshot.inspection.skipped.total))
}

@Composable
private fun MotionSummaryCard(snapshot: AnalysisSnapshot, onOpen: () -> Unit) = StatusCard {
    Text(stringResource(R.string.motion_photo_title), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.motion_photo_count, snapshot.motionSummary.count))
    Text(stringResource(R.string.total_file_size, formatFileSize(snapshot.motionSummary.totalFileBytes)))
    Text(
        stringResource(
            R.string.estimated_motion_size,
            formatFileSize(snapshot.motionSummary.estimatedMotionBytes),
        )
    )
    TextButton(onClick = onOpen) { Text(stringResource(R.string.open_list)) }
}

@Composable
private fun CompressionSummaryCard(snapshot: AnalysisSnapshot, onOpen: () -> Unit) = StatusCard {
    Text(
        stringResource(R.string.compression_candidate_title),
        style = MaterialTheme.typography.titleLarge,
    )
    Text(
        stringResource(
            R.string.default_compression_candidate_count,
            snapshot.defaultCompressionCandidateCount,
        )
    )
    Text(stringResource(R.string.compression_candidate_warning))
    TextButton(onClick = onOpen) { Text(stringResource(R.string.open_list)) }
}

@Composable
private fun DuplicateSummaryCard(
    category: DuplicateCategory,
    count: Int,
    onOpen: (DuplicateCategory) -> Unit,
) = StatusCard {
    Text(category.displayName(), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.candidate_group_count, count))
    Text(stringResource(R.string.duplicate_not_definitive))
    TextButton(onClick = { onOpen(category) }) { Text(stringResource(R.string.open_group_list)) }
}

@Composable
private fun MotionPhotoCard(
    photo: PhotoMetadata,
    selected: Boolean,
    selectionEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
) = StatusCard {
    PhotoSelectionControl(photo, selected, selectionEnabled, onTogglePhotoSelection)
    Text(photo.displayName, style = MaterialTheme.typography.titleMedium)
    Text(photo.relativePath, style = MaterialTheme.typography.bodySmall)
    MetadataLine(stringResource(R.string.motion_status), photo.motionPhotoStatus.displayName())
    MetadataLine(stringResource(R.string.total_size), formatFileSize(photo.sizeBytes))
    MetadataLine(stringResource(R.string.still_part), formatFileSize(photo.estimatedStillBytes))
    MetadataLine(stringResource(R.string.motion_part), formatFileSize(photo.estimatedMotionBytes))
}

@Composable
private fun CompressionCandidateCard(
    photo: PhotoMetadata,
    selected: Boolean,
    selectionEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
) = StatusCard {
    PhotoSelectionControl(photo, selected, selectionEnabled, onTogglePhotoSelection)
    Text(stringResource(R.string.compression_candidate_badge), fontWeight = FontWeight.Bold)
    Text(photo.displayName, style = MaterialTheme.typography.titleMedium)
    MetadataLine(stringResource(R.string.file_size), formatFileSize(photo.sizeBytes))
    MetadataLine(stringResource(R.string.resolution), formatResolution(photo))
    MetadataLine(stringResource(R.string.mime_type), photo.mimeType)
    MetadataLine(stringResource(R.string.exif_make), photo.exifMake ?: stringResource(R.string.unknown))
    MetadataLine(stringResource(R.string.exif_model), photo.exifModel ?: stringResource(R.string.unknown))
    MetadataLine(stringResource(R.string.captured_at), photo.capturedAt ?: stringResource(R.string.unknown))
    MetadataLine(stringResource(R.string.device_origin), photo.deviceOrigin.displayName())
}

@Composable
private fun BasicPhotoCard(
    photo: PhotoMetadata,
    selected: Boolean,
    selectionEnabled: Boolean,
    onTogglePhotoSelection: (PhotoMetadata) -> Unit,
) = StatusCard {
    PhotoSelectionControl(photo, selected, selectionEnabled, onTogglePhotoSelection)
    Text(photo.displayName, style = MaterialTheme.typography.titleMedium)
    Text(photo.relativePath, style = MaterialTheme.typography.bodySmall)
    Text(formatFileSize(photo.sizeBytes))
}

@Composable
private fun PhotoSelectionControl(
    photo: PhotoMetadata,
    selected: Boolean,
    enabled: Boolean,
    onToggle: (PhotoMetadata) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle(photo) },
            enabled = enabled,
        )
        Text(stringResource(R.string.select_for_deletion))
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
private fun titleFor(view: GalleryView, category: DuplicateCategory): String = when (view) {
    GalleryView.OVERVIEW -> stringResource(R.string.inspector_title)
    GalleryView.MOTION -> stringResource(R.string.motion_photo_title)
    GalleryView.COMPRESSION -> stringResource(R.string.compression_candidate_title)
    GalleryView.DUPLICATE_GROUPS -> category.displayName()
    GalleryView.DUPLICATE_DETAIL -> stringResource(R.string.duplicate_group_detail)
}

@Composable
private fun DuplicateCategory.displayName(): String = when (this) {
    DuplicateCategory.FILENAME -> stringResource(R.string.filename_candidate_title)
    DuplicateCategory.SIZE -> stringResource(R.string.size_candidate_title)
    DuplicateCategory.HIGH_CONFIDENCE -> stringResource(R.string.high_confidence_candidate_title)
}

@Composable
private fun MotionPhotoStatus.displayName(): String = when (this) {
    MotionPhotoStatus.MOTION -> stringResource(R.string.motion_status_motion)
    MotionPhotoStatus.NOT_MOTION -> stringResource(R.string.motion_status_not_motion)
    MotionPhotoStatus.UNKNOWN -> stringResource(R.string.unknown)
}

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

private fun DuplicateCandidates.groups(category: DuplicateCategory) = when (category) {
    DuplicateCategory.FILENAME -> filenameCandidates
    DuplicateCategory.SIZE -> exactSizeCandidates
    DuplicateCategory.HIGH_CONFIDENCE -> highConfidenceCandidates
}

private enum class GalleryView {
    OVERVIEW,
    MOTION,
    COMPRESSION,
    DUPLICATE_GROUPS,
    DUPLICATE_DETAIL,
}

private enum class DuplicateCategory {
    FILENAME,
    SIZE,
    HIGH_CONFIDENCE,
}

private data class CompressionFilter(
    val includeOther: Boolean,
    val includeUnknown: Boolean,
    val thresholdMiB: Int,
)

private val THRESHOLD_CHOICES = listOf(5, 10, 25, 50)
private val TIMESTAMP_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private const val DEFAULT_THRESHOLD_MIB = 10
private const val INITIAL_DETAIL_LIMIT = 200
private const val DETAIL_PAGE_SIZE = 200
