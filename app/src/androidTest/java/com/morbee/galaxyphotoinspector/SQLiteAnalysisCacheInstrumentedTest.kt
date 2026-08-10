package com.morbee.galaxyphotoinspector

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.morbee.galaxyphotoinspector.data.cache.SQLiteAnalysisCache
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SQLiteAnalysisCacheInstrumentedTest {
    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var cache: SQLiteAnalysisCache

    @Before
    fun setUp() {
        context.deleteDatabase(TEST_DATABASE)
        cache = SQLiteAnalysisCache(context, databaseName = TEST_DATABASE)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(TEST_DATABASE)
    }

    @Test
    fun storesOnlyMetadataForMatchingSelectedTreeAndCanBeCleared() = runBlocking {
        val inspection = FolderInspection(
            folderName = "Camera",
            photos = listOf(
                PhotoMetadata(
                    documentId = "id-1",
                    documentUri = "content://selected/document/id-1",
                    displayName = "photo.jpg",
                    relativePath = "Nested/photo.jpg",
                    mimeType = "image/jpeg",
                    sizeBytes = 12_345L,
                    lastModifiedMillis = 99L,
                    width = 4_000,
                    height = 3_000,
                    exifMake = "samsung",
                    exifModel = "SM-S938B",
                    capturedAt = "2026:08:10 10:00:00",
                    deviceOrigin = DeviceOrigin.CURRENT_DEVICE,
                    motionPhotoStatus = MotionPhotoStatus.MOTION,
                    estimatedStillBytes = 10_000L,
                    estimatedMotionBytes = 2_345L,
                )
            ),
            analyzedAtMillis = 123L,
        )

        cache.replace(TREE, inspection)

        assertEquals(inspection, cache.load(TREE))
        assertNull(cache.load(TreeReference("content://selected/tree/other")))
        cache.clear()
        assertNull(cache.load(TREE))
    }

    private companion object {
        const val TEST_DATABASE = "photo_analysis_cache_instrumented_test.db"
        val TREE = TreeReference("content://selected/tree/root")
    }
}
