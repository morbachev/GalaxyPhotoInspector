package com.morbee.galaxyphotoinspector.domain.analysis

import com.morbee.galaxyphotoinspector.domain.duplicate.DuplicateAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderAnalysisEngineTest {
    @Test
    fun duplicateClassificationRunsOnInjectedCpuDispatcher() = runBlocking {
        val callerThread = Thread.currentThread().name
        var classificationThread: String? = null
        val cpuDispatcher = Executors.newSingleThreadExecutor { task ->
            Thread(task, "photo-classification-cpu")
        }.asCoroutineDispatcher()
        try {
            val engine = FolderAnalysisEngine(
                photoTreeRepository = PhotoTreeRepository { _, _ ->
                    FolderInspection("Camera", listOf(photo("1")))
                },
                photoContentAnalyzer = PhotoContentAnalyzer { photo, _ -> photo },
                analysisCache = InMemoryAnalysisCache(),
                duplicateCandidateAnalyzer = DuplicateAnalyzer { _, _ ->
                    classificationThread = Thread.currentThread().name
                    DuplicateCandidates()
                },
                cpuDispatcher = cpuDispatcher,
            )

            engine.analyze(TREE, DEVICE) {}

            assertTrue(classificationThread?.startsWith("photo-classification-cpu") == true)
            assertNotEquals(callerThread, classificationThread)
        } finally {
            cpuDispatcher.close()
        }
    }

    @Test(timeout = 10_000)
    fun fiftyThousandCachedRowsCanBeClassifiedWithoutStorageRescan() = runBlocking {
        val cached = FolderInspection(
            folderName = "Camera",
            photos = List(50_000) { index -> photo(index.toString(), index.toLong()) },
            analyzedAtMillis = 1L,
        )
        var repositoryCalls = 0
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ ->
                repositoryCalls++
                error("cache load must not rescan storage")
            },
            photoContentAnalyzer = PhotoContentAnalyzer { photo, _ -> photo },
            analysisCache = InMemoryAnalysisCache(cached),
        )

        val result = engine.loadCached(TREE) {}

        assertEquals(0, repositoryCalls)
        assertEquals(50_000, result?.inspection?.photos?.size)
        assertTrue(result?.duplicates?.filenameCandidates?.isEmpty() == true)
    }

    @Test
    fun oneMalformedPhotoDoesNotAbortRemainingPhotoAnalysis() = runBlocking {
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ ->
                FolderInspection("Camera", listOf(photo("broken"), photo("good")))
            },
            photoContentAnalyzer = PhotoContentAnalyzer { photo, _ ->
                if (photo.documentId == "broken") error("invalid EXIF") else photo
            },
            analysisCache = InMemoryAnalysisCache(),
        )

        val result = engine.analyze(TREE, DEVICE) {}

        assertEquals(2, result.inspection.photos.size)
        assertEquals(1, result.inspection.skipped.malformedMetadataFiles)
        assertTrue(result.inspection.photos.any { it.documentId == "good" && it.analysisIssue == null })
    }
}

internal open class InMemoryAnalysisCache(
    var inspection: FolderInspection? = null,
) : AnalysisCache {
    var clearCalls = 0
    var replaceCalls = 0

    override suspend fun load(tree: TreeReference): FolderInspection? = inspection

    override suspend fun replace(tree: TreeReference, inspection: FolderInspection) {
        replaceCalls++
        this.inspection = inspection
    }

    override suspend fun clear() {
        clearCalls++
        inspection = null
    }
}

private fun photo(id: String, size: Long = 1L) = PhotoMetadata(
    documentId = id,
    documentUri = "content://selected/document/$id",
    displayName = "unique-$id.jpg",
    relativePath = "unique-$id.jpg",
    mimeType = "image/jpeg",
    sizeBytes = size,
    lastModifiedMillis = null,
)

private val TREE = TreeReference("content://selected/tree/root")
private val DEVICE = DeviceIdentity("samsung", "SM-S938B")
