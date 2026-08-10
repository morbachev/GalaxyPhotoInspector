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
) {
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
        val analyzedPhotos = ArrayList<PhotoMetadata>(discovered.photos.size)
        var securityFailures = 0
        var ioFailures = 0
        var malformedMetadataFiles = 0

        discovered.photos.forEachIndexed { index, photo ->
            currentCoroutineContext().ensureActive()
            var failureAlreadyCounted = false
            val analyzed = try {
                photoContentAnalyzer.analyze(photo, currentDevice)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: SecurityException) {
                securityFailures++
                failureAlreadyCounted = true
                photo.copy(
                    motionPhotoStatus = MotionPhotoStatus.UNKNOWN,
                    motionPhotoReason = MotionPhotoReason.READ_ERROR,
                    analysisIssue = FileAnalysisIssue.SECURITY,
                )
            } catch (_: IOException) {
                ioFailures++
                failureAlreadyCounted = true
                photo.copy(
                    motionPhotoStatus = MotionPhotoStatus.UNKNOWN,
                    motionPhotoReason = MotionPhotoReason.READ_ERROR,
                    analysisIssue = FileAnalysisIssue.IO,
                )
            } catch (_: RuntimeException) {
                malformedMetadataFiles++
                failureAlreadyCounted = true
                photo.copy(
                    motionPhotoStatus = MotionPhotoStatus.UNKNOWN,
                    motionPhotoReason = MotionPhotoReason.READ_ERROR,
                    analysisIssue = FileAnalysisIssue.MALFORMED_METADATA,
                )
            }
            analyzedPhotos.add(analyzed)
            if (!failureAlreadyCounted) when (analyzed.analysisIssue) {
                FileAnalysisIssue.SECURITY -> securityFailures++
                FileAnalysisIssue.IO -> ioFailures++
                FileAnalysisIssue.MALFORMED_METADATA,
                FileAnalysisIssue.UNSUPPORTED -> malformedMetadataFiles++
                null -> Unit
            }
            if ((index + 1) % PROGRESS_INTERVAL == 0 || index == discovered.photos.lastIndex) {
                onProgress(
                    AnalysisProgress(
                        phase = AnalysisPhase.ANALYZING_CONTENT,
                        completed = index + 1,
                        total = discovered.photos.size,
                        discoveredPhotos = discovered.photos.size,
                        skipped = discovered.skipped.total + securityFailures + ioFailures +
                            malformedMetadataFiles,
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
    }
}
