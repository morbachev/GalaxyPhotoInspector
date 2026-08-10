package com.morbee.galaxyphotoinspector.data.metadata

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.morbee.galaxyphotoinspector.data.saf.isSupportedLocalTreeUri
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnEvidence
import com.morbee.galaxyphotoinspector.domain.model.ProviderColumnState
import com.morbee.galaxyphotoinspector.domain.model.ProviderMetadataEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileEvidence
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileInvestigation
import com.morbee.galaxyphotoinspector.domain.model.RelatedFileRelation
import java.util.Locale

internal data class ProviderInspection(
    val evidence: ProviderMetadataEvidence,
    val providerXmp: ByteArray? = null,
)

/** Queries only the selected document URI and its exact MediaStore counterpart. */
internal class AndroidDiagnosticProviderInspector(context: Context) {
    private val applicationContext = context.applicationContext
    private val resolver = applicationContext.contentResolver

    fun inspect(
        documentUri: Uri,
        cancellationSignal: CancellationSignal,
        checkpoint: () -> Unit,
    ): ProviderInspection {
        val documentColumns = DOCUMENT_COLUMN_SPECS.map { spec ->
            queryColumn(documentUri, spec, cancellationSignal, checkpoint).evidence
        }
        checkpoint()
        val mediaUri = runCatching {
            MediaStore.getMediaUri(applicationContext, documentUri)
        }.getOrNull()
        if (mediaUri == null || mediaUri.authority != MediaStore.AUTHORITY) {
            return ProviderInspection(
                ProviderMetadataEvidence(
                    documentColumns = documentColumns,
                    mediaStoreUriAvailable = false,
                )
            )
        }

        var providerXmp: ByteArray? = null
        val mediaColumns = MEDIA_COLUMN_SPECS.map { spec ->
            val result = queryColumn(mediaUri, spec, cancellationSignal, checkpoint)
            if (spec.name == MediaStore.MediaColumns.XMP) providerXmp = result.payload
            result.evidence
        }
        return ProviderInspection(
            evidence = ProviderMetadataEvidence(
                documentColumns = documentColumns,
                mediaStoreUriAvailable = true,
                mediaStoreColumns = mediaColumns,
            ),
            providerXmp = providerXmp,
        )
    }

    private fun queryColumn(
        uri: Uri,
        spec: ProviderColumnSpec,
        cancellationSignal: CancellationSignal,
        checkpoint: () -> Unit,
    ): ProviderColumnResult {
        checkpoint()
        return try {
            resolver.query(
                uri,
                arrayOf(spec.name),
                null,
                null,
                null,
                cancellationSignal,
            )?.use { cursor ->
                checkpoint()
                if (!cursor.moveToFirst()) {
                    return@use ProviderColumnResult(spec.unavailable())
                }
                val index = cursor.getColumnIndex(spec.name)
                if (index < 0) return@use ProviderColumnResult(spec.unavailable())
                if (cursor.isNull(index)) {
                    return@use ProviderColumnResult(
                        ProviderColumnEvidence(spec.name, ProviderColumnState.NULL_VALUE)
                    )
                }
                readColumn(cursor, index, spec)
            } ?: ProviderColumnResult(spec.unavailable())
        } catch (_: SecurityException) {
            ProviderColumnResult(
                ProviderColumnEvidence(spec.name, ProviderColumnState.PERMISSION_DENIED)
            )
        } catch (_: IllegalArgumentException) {
            ProviderColumnResult(spec.unavailable())
        } catch (_: UnsupportedOperationException) {
            ProviderColumnResult(spec.unavailable())
        } catch (_: RuntimeException) {
            if (cancellationSignal.isCanceled) throw android.os.OperationCanceledException()
            ProviderColumnResult(
                ProviderColumnEvidence(spec.name, ProviderColumnState.ERROR)
            )
        }
    }

    private fun readColumn(
        cursor: Cursor,
        index: Int,
        spec: ProviderColumnSpec,
    ): ProviderColumnResult {
        if (spec.redactValue) {
            return ProviderColumnResult(
                ProviderColumnEvidence(
                    spec.name,
                    ProviderColumnState.PRESENT,
                    "PRESENT_REDACTED",
                )
            )
        }
        if (spec.payloadKind != ProviderPayloadKind.NONE) {
            val bytes = when (cursor.getType(index)) {
                Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(index)
                Cursor.FIELD_TYPE_STRING -> cursor.getString(index).encodeToByteArray()
                else -> null
            } ?: return ProviderColumnResult(
                ProviderColumnEvidence(spec.name, ProviderColumnState.ERROR)
            )
            val bounded = bytes.take(MAX_PROVIDER_PAYLOAD_SUMMARY_BYTES).toByteArray()
            val summary = summarizeProviderPayload(spec.payloadKind, bounded, bytes.size)
            val detectorPayload = bytes.takeIf {
                spec.payloadKind == ProviderPayloadKind.XMP &&
                    it.size <= MAX_DIAGNOSTIC_XMP_BYTES
            }
            return ProviderColumnResult(
                ProviderColumnEvidence(spec.name, ProviderColumnState.PRESENT, summary),
                detectorPayload,
            )
        }
        val summary = when (cursor.getType(index)) {
            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index).toString()
            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index).toString()
            Cursor.FIELD_TYPE_STRING -> cursor.getString(index)
                .take(MAX_PROVIDER_SAFE_VALUE_CHARS)
                .filter(::isSafeProviderCharacter)
                .ifBlank { "PRESENT" }
            Cursor.FIELD_TYPE_BLOB -> "BLOB_PRESENT"
            else -> "PRESENT"
        }
        return ProviderColumnResult(
            ProviderColumnEvidence(spec.name, ProviderColumnState.PRESENT, summary)
        )
    }
}

/** Enumerates only the diagnosed document's parent within the already selected SAF tree. */
internal class AndroidRelatedFileInspector(
    private val resolver: ContentResolver,
) {
    fun inspect(
        treeUri: Uri,
        photo: PhotoMetadata,
        cancellationSignal: CancellationSignal,
        checkpoint: () -> Unit,
    ): RelatedFileInvestigation {
        return try {
            if (!isSupportedLocalTreeUri(treeUri)) {
                return RelatedFileInvestigation(unavailableReason = "UNSUPPORTED_TREE")
            }
            val documentUri = Uri.parse(photo.documentUri)
            val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
            val currentDocumentId = DocumentsContract.getDocumentId(documentUri)
            if (!isDiagnosticDocumentInsideSelectedTree(
                    treeUri,
                    documentUri,
                    photo.documentId,
                )
            ) {
                return RelatedFileInvestigation(unavailableReason = "OUTSIDE_SELECTED_TREE")
            }
            val parentId = currentDocumentId.substringBeforeLast('/', missingDelimiterValue = "")
            if (parentId.isBlank() || !parentId.isInsideOrEqual(treeDocumentId)) {
                return RelatedFileInvestigation(unavailableReason = "PARENT_UNAVAILABLE")
            }
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val targetBase = photo.displayName.basename().normalizedBasename()
            val found = mutableListOf<RelatedFileEvidence>()
            var scanned = 0
            var limitReached = false
            resolver.query(
                childrenUri,
                RELATED_FILE_PROJECTION,
                null,
                null,
                null,
                cancellationSignal,
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID
                )
                val nameIndex = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                )
                val mimeIndex = cursor.getColumnIndexOrThrow(
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                )
                val sizeIndex = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    if (scanned % RELATED_CHECKPOINT_ROWS == 0) checkpoint()
                    if (scanned >= MAX_RELATED_ROWS_SCANNED) {
                        limitReached = true
                        break
                    }
                    scanned++
                    if (cursor.getString(idIndex) == currentDocumentId) continue
                    val name = cursor.getString(nameIndex).orEmpty()
                    val mime = cursor.getString(mimeIndex).orEmpty()
                    val candidateBase = name.basename().normalizedBasename()
                    val sameBase = candidateBase.isNotEmpty() && candidateBase == targetBase
                    val similarBase = targetBase.length >= MIN_RELATED_BASENAME_CHARS &&
                        candidateBase.length >= MIN_RELATED_BASENAME_CHARS &&
                        (candidateBase.startsWith(targetBase) || targetBase.startsWith(candidateBase))
                    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val relations = buildList {
                        if (sameBase) add(RelatedFileRelation.SAME_BASENAME)
                        if (!sameBase && similarBase) add(RelatedFileRelation.SIMILAR_BASENAME)
                        if (name.startsWith('.') && (sameBase || similarBase)) {
                            add(RelatedFileRelation.HIDDEN_NEARBY)
                        }
                        if ((sameBase || similarBase) && extension in SIDECAR_EXTENSIONS) {
                            add(RelatedFileRelation.POSSIBLE_SIDECAR)
                        }
                        if ((sameBase || similarBase) && mime.startsWith("video/")) {
                            add(RelatedFileRelation.POSSIBLE_VIDEO_PAIR)
                        }
                    }
                    if (relations.isNotEmpty() && found.size < MAX_RELATED_RESULTS) {
                        found += RelatedFileEvidence(
                            displayName = name,
                            mimeType = mime,
                            sizeBytes = if (cursor.isNull(sizeIndex)) null else {
                                cursor.getLong(sizeIndex).takeIf { it >= 0L }
                            },
                            relations = relations,
                        )
                    }
                }
            } ?: return RelatedFileInvestigation(unavailableReason = "PROVIDER_NO_CURSOR")
            RelatedFileInvestigation(scanned, limitReached, found.toList())
        } catch (_: SecurityException) {
            RelatedFileInvestigation(unavailableReason = "PERMISSION_DENIED")
        } catch (_: RuntimeException) {
            if (cancellationSignal.isCanceled) throw android.os.OperationCanceledException()
            RelatedFileInvestigation(unavailableReason = "PROVIDER_ERROR")
        }
    }
}

internal fun isDiagnosticDocumentInsideSelectedTree(
    treeUri: Uri,
    documentUri: Uri,
    expectedDocumentId: String,
): Boolean {
    if (!isSupportedLocalTreeUri(treeUri)) return false
    if (documentUri.scheme != ContentResolver.SCHEME_CONTENT) return false
    if (documentUri.authority != treeUri.authority) return false
    return runCatching {
        val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
        val embeddedTreeId = DocumentsContract.getTreeDocumentId(documentUri)
        val documentId = DocumentsContract.getDocumentId(documentUri)
        embeddedTreeId == treeDocumentId &&
            documentId == expectedDocumentId &&
            documentId.isInsideOrEqual(treeDocumentId)
    }.getOrDefault(false)
}

private data class ProviderColumnResult(
    val evidence: ProviderColumnEvidence,
    val payload: ByteArray? = null,
)

internal enum class ProviderPayloadKind { NONE, XMP, OEM_JSON }

private data class ProviderColumnSpec(
    val name: String,
    val redactValue: Boolean = false,
    val payloadKind: ProviderPayloadKind = ProviderPayloadKind.NONE,
) {
    fun unavailable() = ProviderColumnEvidence(name, ProviderColumnState.UNAVAILABLE)
}

internal fun summarizeProviderPayload(
    kind: ProviderPayloadKind,
    boundedBytes: ByteArray,
    actualSize: Int,
): String {
    val prefix = boundedBytes.toString(Charsets.UTF_8)
    val format = when {
        kind == ProviderPayloadKind.XMP -> "XMP"
        prefix.dropWhile(Char::isWhitespace).startsWith('{') ||
            prefix.dropWhile(Char::isWhitespace).startsWith('[') -> "JSON_LIKE"
        else -> "OPAQUE"
    }
    val technicalKeys = if (kind == ProviderPayloadKind.OEM_JSON) {
        JSON_KEY_PATTERN.findAll(prefix)
            .map { match -> match.groupValues[1] }
            .filter { key -> MOTION_RELEVANT_KEY_TOKENS.any(key::containsIgnoringCase) }
            .map { key -> key.take(MAX_PROVIDER_KEY_CHARS).filter(::isSafeProviderCharacter) }
            .filter(String::isNotBlank)
            .distinct()
            .take(MAX_PROVIDER_KEYS)
            .toList()
    } else {
        emptyList()
    }
    return buildString {
        append("bytes=").append(actualSize).append("; format=").append(format)
        if (technicalKeys.isNotEmpty()) append("; technicalKeys=").append(technicalKeys.joinToString())
        if (actualSize > boundedBytes.size) append("; summaryTruncated=true")
    }
}

private fun String.containsIgnoringCase(token: String): Boolean =
    contains(token, ignoreCase = true)

private fun isSafeProviderCharacter(character: Char): Boolean =
    character.isLetterOrDigit() || character in "._:/+-"

private fun String.basename(): String = substringBeforeLast('.', this)

private fun String.normalizedBasename(): String = lowercase(Locale.ROOT)
    .filter(Char::isLetterOrDigit)

private fun String.isInsideOrEqual(root: String): Boolean =
    this == root || if (root.endsWith(':')) startsWith(root) else startsWith("$root/")

private val DOCUMENT_COLUMN_SPECS = listOf(
    ProviderColumnSpec(DocumentsContract.Document.COLUMN_DOCUMENT_ID, redactValue = true),
    ProviderColumnSpec(DocumentsContract.Document.COLUMN_MIME_TYPE),
    ProviderColumnSpec(DocumentsContract.Document.COLUMN_SIZE),
    ProviderColumnSpec(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
    ProviderColumnSpec(DocumentsContract.Document.COLUMN_FLAGS),
)

private val MEDIA_COLUMN_SPECS = listOf(
    ProviderColumnSpec(BaseColumns._ID, redactValue = true),
    ProviderColumnSpec(MediaStore.MediaColumns.MIME_TYPE),
    ProviderColumnSpec(MediaStore.MediaColumns.SIZE),
    ProviderColumnSpec(MediaStore.MediaColumns.WIDTH),
    ProviderColumnSpec(MediaStore.MediaColumns.HEIGHT),
    ProviderColumnSpec(MediaStore.MediaColumns.ORIENTATION),
    ProviderColumnSpec(MediaStore.MediaColumns.DURATION),
    ProviderColumnSpec(MediaStore.MediaColumns.NUM_TRACKS),
    ProviderColumnSpec(MediaStore.MediaColumns.DATE_MODIFIED),
    ProviderColumnSpec(MediaStore.MediaColumns.GENERATION_MODIFIED),
    ProviderColumnSpec(MediaStore.MediaColumns.VOLUME_NAME),
    ProviderColumnSpec(MediaStore.MediaColumns.DOCUMENT_ID, redactValue = true),
    ProviderColumnSpec(MediaStore.MediaColumns.INSTANCE_ID, redactValue = true),
    ProviderColumnSpec(MediaStore.MediaColumns.XMP, payloadKind = ProviderPayloadKind.XMP),
    ProviderColumnSpec(
        MediaStore.MediaColumns.OEM_METADATA,
        payloadKind = ProviderPayloadKind.OEM_JSON,
    ),
)

private val RELATED_FILE_PROJECTION = arrayOf(
    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
    DocumentsContract.Document.COLUMN_MIME_TYPE,
    DocumentsContract.Document.COLUMN_SIZE,
)

private val JSON_KEY_PATTERN = Regex("\\\"([^\\\"\\\\]{1,120})\\\"\\s*:")
private val MOTION_RELEVANT_KEY_TOKENS = listOf(
    "motion",
    "video",
    "camera",
    "samsung",
    "format",
    "container",
)
private val SIDECAR_EXTENSIONS = setOf("xmp", "xml", "json", "mp4", "mov", "aae", "thm")
private const val MAX_PROVIDER_PAYLOAD_SUMMARY_BYTES = 256 * 1024
private const val MAX_PROVIDER_SAFE_VALUE_CHARS = 96
private const val MAX_PROVIDER_KEY_CHARS = 80
private const val MAX_PROVIDER_KEYS = 24
private const val MAX_RELATED_ROWS_SCANNED = 10_000
private const val MAX_RELATED_RESULTS = 24
private const val RELATED_CHECKPOINT_ROWS = 64
private const val MIN_RELATED_BASENAME_CHARS = 4
