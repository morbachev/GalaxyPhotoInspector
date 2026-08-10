package com.morbee.galaxyphotoinspector.domain.duplicate

import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidateGroup
import com.morbee.galaxyphotoinspector.domain.model.DuplicateCandidates
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import java.text.Normalizer
import java.util.Locale

fun interface DuplicateAnalyzer {
    fun analyze(
        photos: List<PhotoMetadata>,
        checkCancellation: () -> Unit,
    ): DuplicateCandidates
}

class DuplicateCandidateAnalyzer : DuplicateAnalyzer {
    override fun analyze(
        photos: List<PhotoMetadata>,
        checkCancellation: () -> Unit,
    ): DuplicateCandidates {
        val filenameGroups = photos.toCandidateGroups(checkCancellation) { filenameKey(it.displayName) }
        val sizeGroups = photos.toCandidateGroups(checkCancellation) { photo ->
            photo.sizeBytes?.takeIf { it >= 0L }
        }
        val highConfidenceGroups = photos.toCandidateGroups(checkCancellation) { photo ->
            photo.sizeBytes?.takeIf { it >= 0L }?.let { filenameKey(photo.displayName) to it }
        }

        return DuplicateCandidates(
            filenameCandidates = filenameGroups,
            exactSizeCandidates = sizeGroups,
            highConfidenceCandidates = highConfidenceGroups,
        )
    }

    fun analyze(photos: List<PhotoMetadata>): DuplicateCandidates = analyze(photos) {}

    internal fun filenameKey(filename: String): String {
        val normalized = Normalizer.normalize(filename.trim(), Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
        val extensionStart = normalized.lastIndexOf('.').takeIf { it > 0 }
        val extension = extensionStart?.let(normalized::substring).orEmpty()
        val originalStem = extensionStart?.let { normalized.substring(0, it) } ?: normalized

        var stem = originalStem.trim()
        while (stem.isNotEmpty()) {
            val withoutNumber = NUMBERED_COPY_SUFFIX.replace(stem, "").trimEnd()
            if (withoutNumber != stem && withoutNumber.isNotEmpty()) {
                stem = withoutNumber
                continue
            }
            val withoutCopyWord = COPY_WORD_SUFFIX.replace(stem, "").trimEnd()
            if (withoutCopyWord != stem && withoutCopyWord.isNotEmpty()) {
                stem = withoutCopyWord
                continue
            }
            break
        }

        return (stem.ifEmpty { originalStem } + extension).trim()
    }
}

private fun <K : Any> List<PhotoMetadata>.toCandidateGroups(
    checkCancellation: () -> Unit,
    keySelector: (PhotoMetadata) -> K?,
): List<DuplicateCandidateGroup> {
    val buckets = HashMap<K, Any>(size.coerceAtMost(MAX_INITIAL_BUCKETS))
    forEachIndexed { index, photo ->
        if (index % CANCELLATION_CHECK_INTERVAL == 0) checkCancellation()
        val key = keySelector(photo) ?: return@forEachIndexed
        when (val existing = buckets[key]) {
            null -> buckets[key] = photo
            is PhotoMetadata -> buckets[key] = mutableListOf(existing, photo)
            else -> {
                @Suppress("UNCHECKED_CAST")
                (existing as MutableList<PhotoMetadata>).add(photo)
            }
        }
    }
    checkCancellation()
    val fileComparator = compareBy<PhotoMetadata> { it.relativePath.lowercase(Locale.ROOT) }
        .thenBy { it.documentId }
    val groups = buckets.values.mapNotNull { value ->
        @Suppress("UNCHECKED_CAST")
        val candidates = value as? MutableList<PhotoMetadata> ?: return@mapNotNull null
        var comparisons = 0
        candidates.sortWith { first, second ->
            if (comparisons++ % SORT_CANCELLATION_CHECK_INTERVAL == 0) checkCancellation()
            fileComparator.compare(first, second)
        }
        DuplicateCandidateGroup(files = candidates)
    }.toMutableList()
    var groupComparisons = 0
    groups.sortWith { first, second ->
        if (groupComparisons++ % SORT_CANCELLATION_CHECK_INTERVAL == 0) checkCancellation()
        GROUP_COMPARATOR.compare(first, second)
    }
    checkCancellation()
    return groups
}

private val NUMBERED_COPY_SUFFIX = Regex("""\s*\(\d+\)\s*$""")
private val COPY_WORD_SUFFIX = Regex("""[\s_-]+(?:copy|コピー|複製)\s*$""")
private const val CANCELLATION_CHECK_INTERVAL = 256
private const val SORT_CANCELLATION_CHECK_INTERVAL = 4_096
private const val MAX_INITIAL_BUCKETS = 65_536
private val GROUP_COMPARATOR =
    compareByDescending<DuplicateCandidateGroup> { it.files.size }
        .thenBy { it.files.first().relativePath.lowercase(Locale.ROOT) }
