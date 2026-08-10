package com.morbee.galaxyphotoinspector

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.morbee.galaxyphotoinspector.data.mediastore.MediaStorePhotoRepository
import com.morbee.galaxyphotoinspector.data.permission.AndroidPhotoAccessProvider
import com.morbee.galaxyphotoinspector.ui.gallery.GalleryRoute
import com.morbee.galaxyphotoinspector.ui.gallery.GalleryViewModel
import com.morbee.galaxyphotoinspector.ui.theme.GalaxyPhotoInspectorTheme

class MainActivity : ComponentActivity() {
    private val galleryViewModel: GalleryViewModel by viewModels {
        GalleryViewModel.Factory(
            photoRepository = MediaStorePhotoRepository(contentResolver),
            photoAccessProvider = AndroidPhotoAccessProvider(applicationContext),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GalaxyPhotoInspectorTheme {
                GalleryRoute(viewModel = galleryViewModel)
            }
        }
    }
}
