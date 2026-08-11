package com.morbee.galaxyphotoinspector.domain.analysis

import com.morbee.galaxyphotoinspector.domain.duplicate.DuplicateAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderAnalysisEngineTest {
    @Test(timeout = 10_000)
    fun boundedWorkersHandleThreeHundredOneThousandAndTenThousandRows() = runBlocking {
        listOf(300, 1_000, 10_000).forEach { count ->
            var analysisCalls = 0
            val engine = FolderAnalysisEngine(
                photoTreeRepository = PhotoTreeRepository { _, _ ->
                    FolderInspection("Camera", List(count) { index -> photo(index.toString()) })
                },
                photoContentAnalyzer = PhotoContentAnalyzer { photo, _ ->
                    analysisCalls++
                    photo.analyzed()
                },
                analysisCache = InMemoryAnalysisCache(),
                duplicateCandidateAnalyzer = DuplicateAnalyzer { _, _ -> DuplicateCandidates() },
            )

            val result = engine.analyze(TreeReference("content://selected/tree/$count"), DEVICE) {}

            assertEquals(count, analysisCalls)
            assertEquals(count, result.inspection.photos.size)
        }
    }

    @Test
    fun contentAnalysisUsesAtMostThreeConcurrentWorkers() = runBlocking {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ ->
                FolderInspection("Camera", List(300) { index -> photo(index.toString()) })
            },
            photoContentAnalyzer = PhotoContentAnalyzer { photo, _ ->
                val now = active.incrementAndGet()
                maximum.updateAndGet { previous -> maxOf(previous, now) }
                try {
                    delay(1)
                    photo.analyzed()
                } finally {
                    active.decrementAndGet()
                }
            },
            analysisCache = InMemoryAnalysisCache(),
            duplicateCandidateAnalyzer = DuplicateAnalyzer { _, _ -> DuplicateCandidates() },
        )

        engine.analyze(TREE, DEVICE) {}

        assertTrue(maximum.get() in 2..3)
    }

    @Test
    fun oneThousandUnchangedRowsReuseCacheWithoutDeepAnalysis() = runBlocking {
        val rows = List(1_000) { index -> photo(index.toString()) }
        val cache = InMemoryAnalysisCache(
            FolderInspection("Camera", rows.map { it.analyzed() }, analyzedAtMillis = 1L)
        )
        var analysisCalls = 0
        val progress = mutableListOf<com.morbee.galaxyphotoinspector.domain.model.AnalysisProgress>()
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ -> FolderInspection("Camera", rows) },
            photoContentAnalyzer = PhotoContentAnalyzer { photo, _ ->
                analysisCalls++
                photo.analyzed()
            },
            analysisCache = cache,
            duplicateCandidateAnalyzer = DuplicateAnalyzer { _, _ -> DuplicateCandidates() },
        )

        engine.analyze(TREE, DEVICE, progress::add)

        assertEquals(0, analysisCalls)
        val analysisProgress = progress.last {
            it.phase == com.morbee.galaxyphotoinspector.domain.model.AnalysisPhase.ANALYZING_CONTENT
        }
        assertEquals(1_000, analysisProgress.reusedPhotos)
        assertEquals(0, analysisProgress.deepAnalyzedPhotos)
    }

    @Test
    fun onlyThreeChangedAndTwoAddedRowsAreDeepAnalyzed() = runBlocking {
        val cached = List(1_000) { index -> photo(index.toString()).analyzed() }
        val current = List(1_002) { index ->
            when (index) {
                0 -> photo("0", size = 2L)
                1 -> photo("1").copy(lastModifiedMillis = 2L)
                2 -> photo("2").copy(mimeType = "image/heic")
                else -> photo(index.toString())
            }
        }
        var analysisCalls = 0
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ -> FolderInspection("Camera", current) },
            photoContentAnalyzer = PhotoContentAnalyzer { photo, _ ->
                analysisCalls++
                photo.analyzed()
            },
            analysisCache = InMemoryAnalysisCache(FolderInspection("Camera", cached)),
            duplicateCandidateAnalyzer = DuplicateAnalyzer { _, _ -> DuplicateCandidates() },
        )

        val result = engine.analyze(TREE, DEVICE) {}

        assertEquals(5, analysisCalls)
        assertEquals(1_002, result.inspection.photos.size)
    }

    @Test
    fun removedRowsDisappearWhileUnchangedSurvivorsReuseCachedAnalysis() = runBlocking {
        val removed = photo("removed").analyzed()
        val survivor = photo("survivor").analyzed()
        var analysisCalls = 0
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ ->
                FolderInspection("Camera", listOf(photo("survivor")))
            },
            photoContentAnalyzer = PhotoContentAnalyzer { current, _ ->
                analysisCalls++
                current.analyzed()
            },
            analysisCache = InMemoryAnalysisCache(
                FolderInspection("Camera", listOf(removed, survivor))
            ),
            duplicateCandidateAnalyzer = DuplicateAnalyzer { _, _ -> DuplicateCandidates() },
        )

        val result = engine.analyze(TREE, DEVICE) {}

        assertEquals(0, analysisCalls)
        assertEquals(listOf("survivor"), result.inspection.photos.map { it.documentId })
    }

    @Test
    fun unknownIdentityOrPreviousFailureIsNeverReused() = runBlocking {
        val current = photo("1").copy(sizeBytes = null, lastModifiedMillis = null)
        val cached = current.analyzed().copy(
            analysisIssue = com.morbee.galaxyphotoinspector.domain.model.FileAnalysisIssue.IO,
        )
        var analysisCalls = 0
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ -> FolderInspection("Camera", listOf(current)) },
            photoContentAnalyzer = PhotoContentAnalyzer { photo, _ ->
                analysisCalls++
                photo.analyzed()
            },
            analysisCache = InMemoryAnalysisCache(FolderInspection("Camera", listOf(cached))),
        )

        engine.analyze(TREE, DEVICE) {}

        assertEquals(1, analysisCalls)
    }

    @Test
    fun cancellationStopsWorkersAndNeverPublishesANewCache() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val cache = InMemoryAnalysisCache()
        val engine = FolderAnalysisEngine(
            photoTreeRepository = PhotoTreeRepository { _, _ ->
                FolderInspection("Camera", List(300) { index -> photo(index.toString()) })
            },
            photoContentAnalyzer = PhotoContentAnalyzer { _, _ ->
                started.complete(Unit)
                awaitCancellation()
            },
            analysisCache = cache,
        )
        val job = launch { engine.analyze(TREE, DEVICE) {} }

        started.await()
        job.cancelAndJoin()

        assertEquals(0, cache.replaceCalls)
    }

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
    lastModifiedMillis = 1L,
)

private fun PhotoMetadata.analyzed() = copy(
    motionPhotoStatus = MotionPhotoStatus.NOT_MOTION,
    motionPhotoReason = MotionPhotoReason.NO_MOTION_METADATA_OR_VIDEO,
    analysisIssue = null,
)

private val TREE = TreeReference("content://selected/tree/root")
private val DEVICE = DeviceIdentity("samsung", "SM-S938B")
