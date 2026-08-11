package com.morbee.galaxyphotoinspector.data.copy

internal data class CopyTreeEndpoint(
    val authority: String,
    val treeUri: String,
    val documentId: String,
)

internal fun interface ChildDocumentRelationQuery {
    suspend fun isChild(parent: CopyTreeEndpoint, child: CopyTreeEndpoint): Boolean
}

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
            when {
                childQuery.isChild(source, destination) ->
                    CopyTreeRelation.SOURCE_CONTAINS_DESTINATION
                childQuery.isChild(destination, source) ->
                    CopyTreeRelation.DESTINATION_CONTAINS_SOURCE
                else -> CopyTreeRelation.DISJOINT
            }
        } catch (_: Exception) {
            CopyTreeRelation.UNKNOWN
        }
    }
}

private fun String.exactVolumeId(): String? {
    val separator = indexOf(':')
    return if (separator > 0) substring(0, separator) else null
}
