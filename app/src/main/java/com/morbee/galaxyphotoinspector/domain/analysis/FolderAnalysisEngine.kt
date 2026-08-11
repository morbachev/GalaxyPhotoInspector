package com.morbee.galaxyphotoinspector.domain.analysis

import com.morbee.galaxyphotoinspector.domain.duplicate.DuplicateCandidateAnalyzer
import com.morbee.galaxyphotoinspector.domain.duplicate.DuplicateAnalyzer
import com.morbee.galaxyphotoinspector.domain.model.AnalysisPhase
import com.morbee.galaxyphotoinspector.domain.model.AnalysisProgress
import com.morbee.galaxyphotoinspector.domain.model.AnalysisSnapshot
import com.morbee.galaxyphotoinspector.domain.model.DeviceIdentity
import com.morbee.galaxyphotoinspector.domain.model.FileAnalysisIssue
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoSummary
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.SkipSummary
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import com.morbee.galaxyphotoinspector.domain.repository.PhotoTreeRepository
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class FolderAnalysisEngine(
    private val photoTreeRepository: PhotoTreeRepository,
    private val photoContentAnalyzer: PhotoContentAnalyzer,
    private val analysisCache: AnalysisCache,
    private val duplicateCandidateAnalyzer: DuplicateAnalyzer = DuplicateCandidateAnalyzer(),
    private val cpuDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    analysisWorkerCount: Int = DEFAULT_ANALYSIS_WORKERS,
) {
    private val analysisWorkerCount = analysisWorkerCount.coerceIn(1, MAX_ANALYSIS_WORKERS)

    suspend fun loadCached(
        tree: TreeReference,
        onProgress: (AnalysisProgress) -> Unit,
    ): AnalysisSnapshot? {
        onProgress(AnalysisProgress(AnalysisPhase.LOADING_CACHE))
        val inspection = analysisCache.load(tree) ?: return null
        onProgress(
            AnalysisProgress(
                phase = AnalysisPhase.CLASSIFYING,
                completed = inspection.photos.size,
                total = inspection.photos.size,
                discoveredPhotos = inspection.photos.size,
                skipped = inspection.skipped.total,
            )
        )
        return createSnapshot(inspection)
    }

    suspend fun analyze(
        tree: TreeReference,
        currentDevice: DeviceIdentity,
        onProgress: (AnalysisProgress) -> Unit,
    ): AnalysisSnapshot {
        val discovered = photoTreeRepository.inspect(tree) { progress ->
            onProgress(
                AnalysisProgress(
                    phase = AnalysisPhase.DISCOVERING,
                    completed = progress.visitedEntries,
                    discoveredPhotos = progress.discoveredPhotos,
                    skipped = progress.skipped,
                )
            )
        }
        val cachedByDocumentId = loadReusableCache(tree)
            ?.photos
            ?.associateBy(PhotoMetadata::documentId)
            .orEmpty()
        val analyzedPhotos = ArrayList<PhotoMetadata>(discovered.photos.size)
        var securityFailures = 0
        var ioFailures = 0
        var malformedMetadataFiles = 0
        var reusedPhotos = 0
        var deepAnalyzedPhotos = 0

        discovered.photos.indices.chunked(analysisWorkerCount).forEach { indices ->
            currentCoroutineContext().ensureActive()
            val outcomes = coroutineScope {
                indices.map { index ->
                    async {
                        val photo = discovered.photos[index]
                        val cached = cachedByDocumentId[photo.documentId]
                            ?.takeIf { it.isReusableFor(photo) }
                        if (cached != null) {
                            PhotoAnalysisOutcome(cached, reused = true)
                        } else {
                            analyzePhoto(photo, currentDevice)
                        }
                    }
                }.awaitAll()
            }
            outcomes.forEach { outcome ->
                analyzedPhotos += outcome.photo
                if (outcome.reused) reusedPhotos++ else deepAnalyzedPhotos++
                when (outcome.photo.analysisIssue) {
                    FileAnalysisIssue.SECURITY -> securityFailures++
                    FileAnalysisIssue.IO -> ioFailures++
                    FileAnalysisIssue.MALFORMED_METADATA,
                    FileAnalysisIssue.UNSUPPORTED -> malformedMetadataFiles++
                    null -> Unit
                }
            }
            val completed = analyzedPhotos.size
            if (completed % PROGRESS_INTERVAL < analysisWorkerCount ||
                completed == discovered.photos.size
            ) {
                onProgress(
                    AnalysisProgress(
                        phase = AnalysisPhase.ANALYZING_CONTENT,
                        completed = completed,
                        total = discovered.photos.size,
                        discoveredPhotos = discovered.photos.size,
                        skipped = discovered.skipped.total + securityFailures + ioFailures +
                            malformedMetadataFiles,
                        reusedPhotos = reusedPhotos,
                        deepAnalyzedPhotos = deepAnalyzedPhotos,
                    )
                )
            }
        }

        val inspection = discovered.copy(
            photos = analyzedPhotos,
            skipped = discovered.skipped.copy(
                securityFailures = discovered.skipped.securityFailures + securityFailures,
                ioFailures = discovered.skipped.ioFailures + ioFailures,
                malformedMetadataFiles = discovered.skipped.malformedMetadataFiles +
                    malformedMetadataFiles,
            ),
            analyzedAtMillis = clock(),
        )
        onProgress(
            AnalysisProgress(
                phase = AnalysisPhase.CLASSIFYING,
                completed = inspection.photos.size,
                total = inspection.photos.size,
                discoveredPhotos = inspection.photos.size,
                skipped = inspection.skipped.total,
            )
        )
        val snapshot = createSnapshot(inspection)
        currentCoroutineContext().ensureActive()
        onProgress(
            AnalysisProgress(
                phase = AnalysisPhase.SAVING_CACHE,
                completed = inspection.photos.size,
                total = inspection.photos.size,
                discoveredPhotos = inspection.photos.size,
                skipped = inspection.skipped.total,
            )
        )
        analysisCache.replace(tree, inspection)
        return snapshot
    }

    private suspend fun loadReusableCache(tree: TreeReference): FolderInspection? = try {
        analysisCache.load(tree)
    } catch (exception: CancellationException) {
        throw exception
    } catch (_: Exception) {
        null
    }

    private suspend fun analyzePhoto(
        photo: PhotoMetadata,
        currentDevice: DeviceIdentity,
    ): PhotoAnalysisOutcome {
        val analyzed = try {
            photoContentAnalyzer.analyze(photo, currentDevice)
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: SecurityException) {
            photo.failedWith(FileAnalysisIssue.SECURITY)
        } catch (_: IOException) {
            photo.failedWith(FileAnalysisIssue.IO)
        } catch (_: RuntimeException) {
            photo.failedWith(FileAnalysisIssue.MALFORMED_METADATA)
        }
        return PhotoAnalysisOutcome(analyzed, reused = false)
    }

    suspend fun clearCache() {
        analysisCache.clear()
    }

    private suspend fun createSnapshot(inspection: FolderInspection) = withContext(cpuDispatcher) {
        val analysisContext = currentCoroutineContext()
        val duplicates = duplicateCandidateAnalyzer.analyze(inspection.photos) {
            analysisContext.ensureActive()
        }
        var motionCount = 0
        var motionUnknownCount = 0
        var notMotionCount = 0
        var motionFileBytes = 0L
        var estimatedMotionBytes = 0L
        var compressionCandidates = 0
        var compressionCandidateBytes = 0L
        var totalFileBytes = 0L
        inspection.photos.forEachIndexed { index, photo ->
            if (index % SUMMARY_CANCELLATION_INTERVAL == 0) {
                currentCoroutineContext().ensureActive()
            }
            val photoBytes = photo.sizeBytes ?: 0L
            totalFileBytes += photoBytes
            when (photo.motionPhotoStatus) {
                MotionPhotoStatus.MOTION -> {
                    motionCount++
                    motionFileBytes += photoBytes
                    estimatedMotionBytes += photo.estimatedMotionBytes ?: 0L
                }
                MotionPhotoStatus.UNKNOWN -> motionUnknownCount++
                MotionPhotoStatus.NOT_MOTION -> notMotionCount++
            }
            if (photo.sizeBytes != null &&
                photo.sizeBytes >= DEFAULT_COMPRESSION_THRESHOLD_BYTES &&
                photo.deviceOrigin != com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin.CURRENT_DEVICE
            ) {
                compressionCandidates++
                compressionCandidateBytes += photoBytes
            }
        }
        AnalysisSnapshot(
            inspection = inspection,
            duplicates = duplicates,
            motionSummary = MotionPhotoSummary(
                count = motionCount,
                unknownCount = motionUnknownCount,
                notMotionCount = notMotionCount,
                totalFileBytes = motionFileBytes,
                estimatedMotionBytes = estimatedMotionBytes,
            ),
            defaultCompressionCandidateCount = compressionCandidates,
            totalFileBytes = totalFileBytes,
            defaultCompressionCandidateBytes = compressionCandidateBytes,
        )
    }

    private companion object {
        const val PROGRESS_INTERVAL = 25
        const val SUMMARY_CANCELLATION_INTERVAL = 256
        const val DEFAULT_COMPRESSION_THRESHOLD_BYTES = 10L * 1024L * 1024L
        const val DEFAULT_ANALYSIS_WORKERS = 3
        const val MAX_ANALYSIS_WORKERS = 4
    }
}

private data class PhotoAnalysisOutcome(
    val photo: PhotoMetadata,
    val reused: Boolean,
)

private fun PhotoMetadata.isReusableFor(current: PhotoMetadata): Boolean =
    analysisIssue == null &&
        motionPhotoReason != MotionPhotoReason.NOT_ANALYZED &&
        current.sizeBytes != null &&
        current.lastModifiedMillis != null &&
        documentId == current.documentId &&
        documentUri == current.documentUri &&
        displayName == current.displayName &&
        relativePath == current.relativePath &&
        mimeType == current.mimeType &&
        sizeBytes == current.sizeBytes &&
        lastModifiedMillis == current.lastModifiedMillis

private fun PhotoMetadata.failedWith(issue: FileAnalysisIssue): PhotoMetadata = copy(
    motionPhotoStatus = MotionPhotoStatus.UNKNOWN,
    motionPhotoReason = MotionPhotoReason.READ_ERROR,
    analysisIssue = issue,
)
