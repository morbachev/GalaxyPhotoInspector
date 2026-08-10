package com.morbee.galaxyphotoinspector.ui.gallery

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.morbee.galaxyphotoinspector.data.concurrency.CancellableBlockingCall
import com.morbee.galaxyphotoinspector.data.concurrency.executeCancellableBlocking
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

internal fun interface ThumbnailLoader {
    suspend fun load(uri: Uri, size: Size): ImageBitmap
}

internal class ContentResolverThumbnailLoader(
    private val contentResolver: ContentResolver,
    private val executor: Executor = Dispatchers.IO.asExecutor(),
) : ThumbnailLoader {
    override suspend fun load(uri: Uri, size: Size): ImageBitmap = executeCancellableBlocking(
        call = ThumbnailCall(contentResolver, uri, size),
        executor = executor,
    )
}

internal sealed interface ThumbnailLoadResult<out T> {
    data class Loaded<T>(val value: T) : ThumbnailLoadResult<T>

    data object PermissionChanged : ThumbnailLoadResult<Nothing>

    data object Unavailable : ThumbnailLoadResult<Nothing>
}

internal suspend fun <T> loadThumbnailResult(load: suspend () -> T): ThumbnailLoadResult<T> = try {
    ThumbnailLoadResult.Loaded(load())
} catch (exception: CancellationException) {
    throw exception
} catch (_: SecurityException) {
    ThumbnailLoadResult.PermissionChanged
} catch (_: Exception) {
    ThumbnailLoadResult.Unavailable
}

private class ThumbnailCall(
    private val contentResolver: ContentResolver,
    private val uri: Uri,
    private val size: Size,
) : CancellableBlockingCall<ImageBitmap> {
    private val cancellationSignal = CancellationSignal()

    override fun execute(isCancelled: () -> Boolean): ImageBitmap {
        if (isCancelled()) throw CancellationException("Thumbnail load was cancelled.")
        val bitmap = contentResolver.loadThumbnail(uri, size, cancellationSignal)
        if (isCancelled()) throw CancellationException("Thumbnail load was cancelled.")
        return bitmap.asImageBitmap()
    }

    override fun cancel() {
        cancellationSignal.cancel()
    }
}
