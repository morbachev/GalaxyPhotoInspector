package com.morbee.galaxyphotoinspector.ui.gallery

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.morbee.galaxyphotoinspector.R
import com.morbee.galaxyphotoinspector.data.saf.ReadOnlyOpenDocumentTree
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidateGroup
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.ui.theme.GalaxyPhotoInspectorTheme
import java.util.Locale

@Composable
fun GalleryRoute(
    viewModel: GalleryViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val refreshCoordinator = remember { FolderPickerRefreshCoordinator() }
    val folderLauncher = rememberLauncherForActivityResult(ReadOnlyOpenDocumentTree()) { uri ->
        refreshCoordinator.onPickerResult()
        if (uri == null) {
            viewModel.refresh()
        } else {
            viewModel.selectFolder(TreeReference(uri.toString()))
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (refreshCoordinator.shouldRefreshOnResume()) viewModel.refresh()
    }

    GalleryScreen(
        uiState = uiState,
        onSelectFolder = {
            refreshCoordinator.onPickerStarted()
            folderLauncher.launch(uiState.selectedTree?.value?.let(Uri::parse))
        },
        onRetry = viewModel::refresh,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(
    uiState: GalleryUiState,
    onSelectFolder: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = { TopAppBar(title = { Text(stringResource(R.string.inspector_title)) }) },
    ) { innerPadding ->
        GalleryContent(
            uiState = uiState,
            onSelectFolder = onSelectFolder,
            onRetry = onRetry,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        )
    }
}

@Composable
private fun GalleryContent(
    uiState: GalleryUiState,
    onSelectFolder: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        uiState.isCheckingSelection -> CenteredMessage(modifier) {
            CircularProgressIndicator()
            Text(stringResource(R.string.checking_folder_selection))
        }

        uiState.selectedTree == null -> CenteredMessage(modifier) {
            Text(
                text = stringResource(R.string.folder_not_selected_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(stringResource(R.string.folder_not_selected_description))
            uiState.error?.let { Text(errorMessage(it), color = MaterialTheme.colorScheme.error) }
            Button(onClick = onSelectFolder) {
                Text(stringResource(R.string.select_folder))
            }
        }

        else -> InspectionContent(
            uiState = uiState,
            onSelectFolder = onSelectFolder,
            onRetry = onRetry,
            modifier = modifier,
        )
    }
}

@Composable
private fun InspectionContent(
    uiState: GalleryUiState,
    onSelectFolder: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filenameTitle = stringResource(R.string.filename_candidate_title)
    val filenameDescription = stringResource(R.string.filename_candidate_description)
    val sizeTitle = stringResource(R.string.size_candidate_title)
    val sizeDescription = stringResource(R.string.size_candidate_description)
    val highConfidenceTitle = stringResource(R.string.high_confidence_candidate_title)
    val highConfidenceDescription = stringResource(R.string.high_confidence_candidate_description)
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SelectedFolderCard(
                folderName = uiState.selectedFolderName,
                onSelectFolder = onSelectFolder,
            )
        }

        if (uiState.isLoading && !uiState.hasInspected) {
            item {
                CenteredMessage(Modifier.fillParentMaxHeight(0.6f)) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.inspecting_metadata))
                }
            }
        } else if (uiState.error != null) {
            item {
                CenteredMessage(Modifier.fillParentMaxHeight(0.6f)) {
                    Text(errorMessage(uiState.error), color = MaterialTheme.colorScheme.error)
                    Button(
                        onClick = if (uiState.error == GalleryError.LOCAL_FOLDER_REQUIRED) {
                            onSelectFolder
                        } else {
                            onRetry
                        }
                    ) {
                        Text(
                            if (uiState.error == GalleryError.LOCAL_FOLDER_REQUIRED) {
                                stringResource(R.string.select_folder_again)
                            } else {
                                stringResource(R.string.retry)
                            }
                        )
                    }
                }
            }
        } else if (uiState.hasInspected) {
            item {
                Text(
                    text = stringResource(R.string.metadata_photo_count, uiState.photoCount),
                    modifier = Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            candidateSection(
                title = filenameTitle,
                description = filenameDescription,
                groups = uiState.candidates.filenameCandidates,
            )
            candidateSection(
                title = sizeTitle,
                description = sizeDescription,
                groups = uiState.candidates.exactSizeCandidates,
            )
            candidateSection(
                title = highConfidenceTitle,
                description = highConfidenceDescription,
                groups = uiState.candidates.highConfidenceCandidates,
            )
            item {
                Text(
                    text = stringResource(R.string.read_only_notice),
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.candidateSection(
    title: String,
    description: String,
    groups: List<DuplicateCandidateGroup>,
) {
    item {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(description, style = MaterialTheme.typography.bodySmall)
            Text(
                stringResource(R.string.candidate_group_count, groups.size),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
    if (groups.isEmpty()) {
        item {
            Text(
                text = stringResource(R.string.no_candidates),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    } else {
        items(groups) { group -> CandidateGroupCard(group) }
    }
}

@Composable
private fun SelectedFolderCard(
    folderName: String?,
    onSelectFolder: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(
                    R.string.current_folder,
                    folderName ?: stringResource(R.string.selected_folder_placeholder),
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(stringResource(R.string.selected_tree_scope))
            TextButton(
                onClick = onSelectFolder,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text(stringResource(R.string.change_folder))
            }
        }
    }
}

@Composable
private fun CandidateGroupCard(group: DuplicateCandidateGroup) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = stringResource(R.string.candidate_file_count, group.files.size),
                style = MaterialTheme.typography.titleSmall,
            )
            group.files.forEachIndexed { index, photo ->
                if (index > 0) HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Text(photo.displayName, style = MaterialTheme.typography.bodyLarge)
                Text(photo.relativePath, style = MaterialTheme.typography.bodySmall)
                Text(formatFileSize(photo.sizeBytes), style = MaterialTheme.typography.labelMedium)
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
private fun errorMessage(error: GalleryError): String = when (error) {
    GalleryError.ACCESS_LOST -> stringResource(R.string.folder_access_lost)
    GalleryError.SCAN_FAILED -> stringResource(R.string.folder_inspection_failed)
    GalleryError.LOCAL_FOLDER_REQUIRED -> stringResource(R.string.local_folder_required)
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

@Preview(showBackground = true)
@Composable
private fun GalleryScreenPreview() {
    GalaxyPhotoInspectorTheme {
        GalleryScreen(
            uiState = GalleryUiState(
                isCheckingSelection = false,
                selectedTree = TreeReference("content://local/tree/example"),
                selectedFolderName = "Camera",
                hasInspected = true,
                photoCount = 0,
                candidates = DuplicateCandidates(),
            ),
            onSelectFolder = {},
            onRetry = {},
        )
    }
}
