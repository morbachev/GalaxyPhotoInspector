package com.morbee.galaxyphotoinspector.data.cache

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.morbee.galaxyphotoinspector.domain.analysis.AnalysisCache
import com.morbee.galaxyphotoinspector.domain.model.DeviceOrigin
import com.morbee.galaxyphotoinspector.domain.model.FileAnalysisIssue
import com.morbee.galaxyphotoinspector.domain.model.FolderInspection
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoStatus
import com.morbee.galaxyphotoinspector.domain.model.MotionPhotoReason
import com.morbee.galaxyphotoinspector.domain.model.PhotoMetadata
import com.morbee.galaxyphotoinspector.domain.model.SkipSummary
import com.morbee.galaxyphotoinspector.domain.model.TreeReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class SQLiteAnalysisCache(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    databaseName: String = DATABASE_NAME,
) : AnalysisCache {
    private val databaseHelper = CacheDatabaseHelper(context.applicationContext, databaseName)

    override suspend fun load(tree: TreeReference): FolderInspection? = withContext(ioDispatcher) {
        val operationContext = currentCoroutineContext()
        operationContext.ensureActive()
        val database = databaseHelper.readableDatabase
        val header = database.query(
            HEADER_TABLE,
            null,
            "$COL_TREE_URI = ?",
            arrayOf(tree.value),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            operationContext.ensureActive()
            if (!cursor.moveToFirst()) return@withContext null
            CacheHeader(
                folderName = cursor.string(COL_FOLDER_NAME).orEmpty(),
                analyzedAtMillis = cursor.long(COL_ANALYZED_AT) ?: 0L,
                skipped = SkipSummary(
                    malformedDocumentRows = cursor.int(COL_MALFORMED_ROWS) ?: 0,
                    skippedDirectories = cursor.int(COL_SKIPPED_DIRECTORIES) ?: 0,
                    securityFailures = cursor.int(COL_SECURITY_FAILURES) ?: 0,
                    ioFailures = cursor.int(COL_IO_FAILURES) ?: 0,
                    malformedMetadataFiles = cursor.int(COL_MALFORMED_FILES) ?: 0,
                ),
            )
        }
        var malformedCachedRows = 0
        val photos = database.query(
            PHOTO_TABLE,
            null,
            null,
            null,
            null,
            null,
            COL_POSITION,
        ).use { cursor ->
            buildList(cursor.count.coerceAtMost(MAX_PREALLOCATED_ROWS)) {
                var rowIndex = 0
                while (cursor.moveToNext()) {
                    if (rowIndex % CANCELLATION_CHECK_INTERVAL == 0) {
                        operationContext.ensureActive()
                    }
                    val photo = runCatching { cursor.toPhotoMetadata() }.getOrNull()
                    if (photo == null) malformedCachedRows++ else add(photo)
                    rowIndex++
                }
            }
        }
        operationContext.ensureActive()
        FolderInspection(
            folderName = header.folderName,
            photos = photos,
            skipped = header.skipped.copy(
                malformedMetadataFiles = header.skipped.malformedMetadataFiles +
                    malformedCachedRows,
            ),
            analyzedAtMillis = header.analyzedAtMillis,
        )
    }

    override suspend fun replace(
        tree: TreeReference,
        inspection: FolderInspection,
    ) = withContext(ioDispatcher) {
        val operationContext = currentCoroutineContext()
        operationContext.ensureActive()
        val database = databaseHelper.writableDatabase
        database.beginTransaction()
        try {
            database.delete(PHOTO_TABLE, null, null)
            database.delete(HEADER_TABLE, null, null)
            database.insertOrThrow(
                HEADER_TABLE,
                null,
                ContentValues().apply {
                    put(COL_TREE_URI, tree.value)
                    put(COL_FOLDER_NAME, inspection.folderName)
                    put(COL_ANALYZED_AT, inspection.analyzedAtMillis)
                    put(COL_MALFORMED_ROWS, inspection.skipped.malformedDocumentRows)
                    put(COL_SKIPPED_DIRECTORIES, inspection.skipped.skippedDirectories)
                    put(COL_SECURITY_FAILURES, inspection.skipped.securityFailures)
                    put(COL_IO_FAILURES, inspection.skipped.ioFailures)
                    put(COL_MALFORMED_FILES, inspection.skipped.malformedMetadataFiles)
                },
            )
            inspection.photos.forEachIndexed { position, photo ->
                if (position % CANCELLATION_CHECK_INTERVAL == 0) {
                    operationContext.ensureActive()
                }
                database.insertOrThrow(
                    PHOTO_TABLE,
                    null,
                    photo.toContentValues(position),
                )
            }
            operationContext.ensureActive()
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    override suspend fun clear() = withContext(ioDispatcher) {
        val operationContext = currentCoroutineContext()
        operationContext.ensureActive()
        val database = databaseHelper.writableDatabase
        database.beginTransaction()
        try {
            database.delete(PHOTO_TABLE, null, null)
            database.delete(HEADER_TABLE, null, null)
            operationContext.ensureActive()
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }
}

private class CacheDatabaseHelper(context: Context, databaseName: String) : SQLiteOpenHelper(
    context,
    databaseName,
    null,
    DATABASE_VERSION,
) {
    override fun onCreate(database: SQLiteDatabase) {
        database.execSQL(
            """
            CREATE TABLE $HEADER_TABLE (
                $COL_TREE_URI TEXT PRIMARY KEY NOT NULL,
                $COL_FOLDER_NAME TEXT NOT NULL,
                $COL_ANALYZED_AT INTEGER NOT NULL,
                $COL_MALFORMED_ROWS INTEGER NOT NULL,
                $COL_SKIPPED_DIRECTORIES INTEGER NOT NULL,
                $COL_SECURITY_FAILURES INTEGER NOT NULL,
                $COL_IO_FAILURES INTEGER NOT NULL,
                $COL_MALFORMED_FILES INTEGER NOT NULL
            )
            """.trimIndent()
        )
        database.execSQL(
            """
            CREATE TABLE $PHOTO_TABLE (
                $COL_DOCUMENT_ID TEXT PRIMARY KEY NOT NULL,
                $COL_POSITION INTEGER NOT NULL,
                $COL_DOCUMENT_URI TEXT NOT NULL,
                $COL_DISPLAY_NAME TEXT NOT NULL,
                $COL_RELATIVE_PATH TEXT NOT NULL,
                $COL_MIME_TYPE TEXT NOT NULL,
                $COL_SIZE_BYTES INTEGER,
                $COL_LAST_MODIFIED INTEGER,
                $COL_WIDTH INTEGER,
                $COL_HEIGHT INTEGER,
                $COL_EXIF_MAKE TEXT,
                $COL_EXIF_MODEL TEXT,
                $COL_EXIF_SOFTWARE TEXT,
                $COL_CAPTURED_AT TEXT,
                $COL_DEVICE_ORIGIN TEXT NOT NULL,
                $COL_MOTION_STATUS TEXT NOT NULL,
                $COL_MOTION_REASON TEXT NOT NULL,
                $COL_STILL_BYTES INTEGER,
                $COL_MOTION_BYTES INTEGER,
                $COL_ANALYSIS_ISSUE TEXT
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(database: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        database.execSQL("DROP TABLE IF EXISTS $PHOTO_TABLE")
        database.execSQL("DROP TABLE IF EXISTS $HEADER_TABLE")
        onCreate(database)
    }
}

private fun PhotoMetadata.toContentValues(position: Int) = ContentValues().apply {
    put(COL_DOCUMENT_ID, documentId)
    put(COL_POSITION, position)
    put(COL_DOCUMENT_URI, documentUri)
    put(COL_DISPLAY_NAME, displayName)
    put(COL_RELATIVE_PATH, relativePath)
    put(COL_MIME_TYPE, mimeType)
    putNullable(COL_SIZE_BYTES, sizeBytes)
    putNullable(COL_LAST_MODIFIED, lastModifiedMillis)
    putNullable(COL_WIDTH, width)
    putNullable(COL_HEIGHT, height)
    putNullable(COL_EXIF_MAKE, exifMake)
    putNullable(COL_EXIF_MODEL, exifModel)
    putNullable(COL_EXIF_SOFTWARE, exifSoftware)
    putNullable(COL_CAPTURED_AT, capturedAt)
    put(COL_DEVICE_ORIGIN, deviceOrigin.name)
    put(COL_MOTION_STATUS, motionPhotoStatus.name)
    put(COL_MOTION_REASON, motionPhotoReason.name)
    putNullable(COL_STILL_BYTES, estimatedStillBytes)
    putNullable(COL_MOTION_BYTES, estimatedMotionBytes)
    putNullable(COL_ANALYSIS_ISSUE, analysisIssue?.name)
}

private fun Cursor.toPhotoMetadata() = PhotoMetadata(
    documentId = requireNotNull(string(COL_DOCUMENT_ID)),
    documentUri = requireNotNull(string(COL_DOCUMENT_URI)),
    displayName = requireNotNull(string(COL_DISPLAY_NAME)),
    relativePath = requireNotNull(string(COL_RELATIVE_PATH)),
    mimeType = requireNotNull(string(COL_MIME_TYPE)),
    sizeBytes = long(COL_SIZE_BYTES),
    lastModifiedMillis = long(COL_LAST_MODIFIED),
    width = int(COL_WIDTH),
    height = int(COL_HEIGHT),
    exifMake = string(COL_EXIF_MAKE),
    exifModel = string(COL_EXIF_MODEL),
    exifSoftware = string(COL_EXIF_SOFTWARE),
    capturedAt = string(COL_CAPTURED_AT),
    deviceOrigin = enumValueOrDefault(string(COL_DEVICE_ORIGIN), DeviceOrigin.UNKNOWN),
    motionPhotoStatus = enumValueOrDefault(string(COL_MOTION_STATUS), MotionPhotoStatus.UNKNOWN),
    motionPhotoReason = enumValueOrDefault(
        string(COL_MOTION_REASON),
        MotionPhotoReason.NOT_ANALYZED,
    ),
    estimatedStillBytes = long(COL_STILL_BYTES),
    estimatedMotionBytes = long(COL_MOTION_BYTES),
    analysisIssue = enumValueOrNull(string(COL_ANALYSIS_ISSUE)),
)

private fun Cursor.string(column: String): String? =
    getColumnIndexOrThrow(column).let { if (isNull(it)) null else getString(it) }

private fun Cursor.long(column: String): Long? =
    getColumnIndexOrThrow(column).let { if (isNull(it)) null else getLong(it) }

private fun Cursor.int(column: String): Int? =
    getColumnIndexOrThrow(column).let { if (isNull(it)) null else getInt(it) }

private inline fun <reified T : Enum<T>> enumValueOrDefault(value: String?, default: T): T =
    enumValueOrNull<T>(value) ?: default

private inline fun <reified T : Enum<T>> enumValueOrNull(value: String?): T? =
    value?.let { stored -> enumValues<T>().firstOrNull { it.name == stored } }

private fun ContentValues.putNullable(key: String, value: String?) {
    if (value == null) putNull(key) else put(key, value)
}

private fun ContentValues.putNullable(key: String, value: Long?) {
    if (value == null) putNull(key) else put(key, value)
}

private fun ContentValues.putNullable(key: String, value: Int?) {
    if (value == null) putNull(key) else put(key, value)
}

private data class CacheHeader(
    val folderName: String,
    val analyzedAtMillis: Long,
    val skipped: SkipSummary,
)

internal const val DATABASE_NAME = "photo_analysis_cache.db"
private const val DATABASE_VERSION = 3
private const val HEADER_TABLE = "analysis_header"
private const val PHOTO_TABLE = "analyzed_photos"
private const val COL_TREE_URI = "tree_uri"
private const val COL_FOLDER_NAME = "folder_name"
private const val COL_ANALYZED_AT = "analyzed_at"
private const val COL_MALFORMED_ROWS = "malformed_rows"
private const val COL_SKIPPED_DIRECTORIES = "skipped_directories"
private const val COL_SECURITY_FAILURES = "security_failures"
private const val COL_IO_FAILURES = "io_failures"
private const val COL_MALFORMED_FILES = "malformed_files"
private const val COL_DOCUMENT_ID = "document_id"
private const val COL_POSITION = "position"
private const val COL_DOCUMENT_URI = "document_uri"
private const val COL_DISPLAY_NAME = "display_name"
private const val COL_RELATIVE_PATH = "relative_path"
private const val COL_MIME_TYPE = "mime_type"
private const val COL_SIZE_BYTES = "size_bytes"
private const val COL_LAST_MODIFIED = "last_modified"
private const val COL_WIDTH = "width"
private const val COL_HEIGHT = "height"
private const val COL_EXIF_MAKE = "exif_make"
private const val COL_EXIF_MODEL = "exif_model"
private const val COL_EXIF_SOFTWARE = "exif_software"
private const val COL_CAPTURED_AT = "captured_at"
private const val COL_DEVICE_ORIGIN = "device_origin"
private const val COL_MOTION_STATUS = "motion_status"
private const val COL_MOTION_REASON = "motion_reason"
private const val COL_STILL_BYTES = "still_bytes"
private const val COL_MOTION_BYTES = "motion_bytes"
private const val COL_ANALYSIS_ISSUE = "analysis_issue"
private const val MAX_PREALLOCATED_ROWS = 100_000
private const val CANCELLATION_CHECK_INTERVAL = 256
