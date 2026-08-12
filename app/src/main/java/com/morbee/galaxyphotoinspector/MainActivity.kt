package com.morbee.galaxyphotoinspector

import android.os.Bundle
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.morbee.galaxyphotoinspector.data.cache.SQLiteAnalysisCache
import com.morbee.galaxyphotoinspector.data.copy.PhotoCopyCoordinator
import com.morbee.galaxyphotoinspector.data.copy.SafCopyDestinationStore
import com.morbee.galaxyphotoinspector.data.deletion.PhotoDeletionCoordinator
import com.morbee.galaxyphotoinspector.data.metadata.AndroidPhotoContentAnalyzer
import com.morbee.galaxyphotoinspector.data.move.CurrentPhotoMoveEligibilityVerifier
import com.morbee.galaxyphotoinspector.data.metadata.AndroidMotionPhotoDiagnosticAnalyzer
import com.morbee.galaxyphotoinspector.data.playback.MotionPhotoPlaybackCoordinator
import com.morbee.galaxyphotoinspector.data.saf.SafFolderSelectionStore
import com.morbee.galaxyphotoinspector.data.saf.SafPhotoTreeRepository
import com.morbee.galaxyphotoinspector.domain.analysis.FolderAnalysisEngine
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.ui.gallery.GalleryRoute
import com.morbee.galaxyphotoinspector.ui.gallery.GalleryViewModel
import com.morbee.galaxyphotoinspector.ui.theme.GalaxyPhotoInspectorTheme
import com.morbee.galaxyphotoinspector.ui.thumbnail.AndroidPhotoThumbnailLoader

class MainActivity : ComponentActivity() {
    private val photoDeletionCoordinator by lazy {
        PhotoDeletionCoordinator(applicationContext)
    }
    private val motionPhotoDiagnosticAnalyzer by lazy {
        AndroidMotionPhotoDiagnosticAnalyzer(applicationContext)
    }
    private val photoCopyCoordinator by lazy {
        PhotoCopyCoordinator(applicationContext)
    }
    private val photoThumbnailLoader by lazy {
        AndroidPhotoThumbnailLoader(applicationContext)
    }
    private val motionPhotoPlaybackCoordinator by lazy {
        MotionPhotoPlaybackCoordinator(applicationContext)
    }
    private val photoContentAnalyzer by lazy {
        AndroidPhotoContentAnalyzer(contentResolver)
    }

    private val galleryViewModel: GalleryViewModel by viewModels {
        val selectionStore = SafFolderSelectionStore(applicationContext)
        GalleryViewModel.Factory(
            analysisEngine = FolderAnalysisEngine(
                photoTreeRepository = SafPhotoTreeRepository(contentResolver),
                photoContentAnalyzer = photoContentAnalyzer,
                analysisCache = SQLiteAnalysisCache(applicationContext),
            ),
            folderSelectionStore = selectionStore,
            copyDestinationStore = SafCopyDestinationStore(applicationContext),
            photoCopyExecutor = photoCopyCoordinator,
            copyTreeRelationValidator = photoCopyCoordinator,
            photoDeletionPreparer = photoDeletionCoordinator,
            currentDevice = DeviceIdentity(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
            ),
            photoMoveEligibilityVerifier = CurrentPhotoMoveEligibilityVerifier(
                analyzer = photoContentAnalyzer,
                currentDevice = DeviceIdentity(
                    manufacturer = Build.MANUFACTURER,
                    model = Build.MODEL,
                ),
            ),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GalaxyPhotoInspectorTheme {
                GalleryRoute(
                    viewModel = galleryViewModel,
                    deletionCoordinator = photoDeletionCoordinator,
                    motionPhotoDiagnosticAnalyzer = motionPhotoDiagnosticAnalyzer,
                    motionPhotoPlaybackCoordinator = motionPhotoPlaybackCoordinator,
                    thumbnailLoader = photoThumbnailLoader,
                )
            }
        }
    }

    override fun onDestroy() {
        photoThumbnailLoader.close()
        super.onDestroy()
    }
}
