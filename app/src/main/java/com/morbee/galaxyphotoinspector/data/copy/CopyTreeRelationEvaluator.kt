package com.morbee.galaxyphotoinspector.data.copy

internal data class CopyTreeEndpoint(
    val authority: String,
    val treeUri: String,
    val documentId: String,
)

internal fun interface ChildDocumentRelationQuery {
    suspend fun isChild(
        parent: CopyTreeEndpoint,
        child: CopyTreeEndpoint,
    ): ChildDocumentRelation
}

internal enum class ChildDocumentRelation { YES, NO, UNKNOWN }

/** Uses exact provider/volume identity plus provider answers; it performs no ID normalization. */
internal class CopyTreeRelationEvaluator(
    private val childQuery: ChildDocumentRelationQuery,
) {
    suspend fun evaluate(
        source: CopyTreeEndpoint,
        destination: CopyTreeEndpoint,
    ): CopyTreeRelation {
        if (source.authority.isEmpty() || source.authority != destination.authority ||
            source.treeUri.isEmpty() || destination.treeUri.isEmpty() ||
            source.documentId.isEmpty() || destination.documentId.isEmpty()
        ) {
            return CopyTreeRelation.UNKNOWN
        }
        if (source.documentId == destination.documentId) return CopyTreeRelation.SAME
        val sourceVolume = source.documentId.exactVolumeId() ?: return CopyTreeRelation.UNKNOWN
        val destinationVolume = destination.documentId.exactVolumeId()
            ?: return CopyTreeRelation.UNKNOWN
        if (sourceVolume != destinationVolume) return CopyTreeRelation.DISJOINT
        return try {
            when (childQuery.isChild(source, destination)) {
                ChildDocumentRelation.YES -> CopyTreeRelation.SOURCE_CONTAINS_DESTINATION
                ChildDocumentRelation.UNKNOWN -> CopyTreeRelation.UNKNOWN
                ChildDocumentRelation.NO -> when (childQuery.isChild(destination, source)) {
                    ChildDocumentRelation.YES ->
                        CopyTreeRelation.DESTINATION_CONTAINS_SOURCE
                    // A provider false alone is not sufficient evidence. Require exact,
                    // segment-aware ExternalStorageProvider document IDs to also prove that
                    // neither tree contains the other.
                    ChildDocumentRelation.NO -> exactDocumentIdRelation(
                        source.documentId,
                        destination.documentId,
                    )
                    ChildDocumentRelation.UNKNOWN -> CopyTreeRelation.UNKNOWN
                }
            }
        } catch (_: Exception) {
            CopyTreeRelation.UNKNOWN
        }
    }
}

private fun exactDocumentIdRelation(source: String, destination: String): CopyTreeRelation {
    val sourceParts = source.documentIdParts() ?: return CopyTreeRelation.UNKNOWN
    val destinationParts = destination.documentIdParts() ?: return CopyTreeRelation.UNKNOWN
    if (sourceParts.first != destinationParts.first) return CopyTreeRelation.DISJOINT
    val sourcePath = sourceParts.second
    val destinationPath = destinationParts.second
    return when {
        sourcePath == destinationPath -> CopyTreeRelation.SAME
        destinationPath.startsWith("$sourcePath/") ->
            CopyTreeRelation.SOURCE_CONTAINS_DESTINATION
        sourcePath.startsWith("$destinationPath/") ->
            CopyTreeRelation.DESTINATION_CONTAINS_SOURCE
        else -> CopyTreeRelation.DISJOINT
    }
}

private fun String.documentIdParts(): Pair<String, String>? {
    val separator = indexOf(':')
    if (separator <= 0) return null
    val volume = substring(0, separator)
    val path = substring(separator + 1).trim('/')
    if (path.isEmpty() || path.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
        return null
    }
    return volume to path
}

private fun String.exactVolumeId(): String? {
    val separator = indexOf(':')
    return if (separator > 0) substring(0, separator) else null
}
