package com.morbee.galaxyphotoinspector.ui.thumbnail

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface ThumbnailSourceResult<out T> {
    data class Loaded<T>(val value: T) : ThumbnailSourceResult<T>
    data class Failed(val reason: ThumbnailFailureReason) : ThumbnailSourceResult<Nothing>
}

internal fun interface ThumbnailSource<T> {
    suspend fun load(request: PhotoThumbnailRequest): ThumbnailSourceResult<T>
}

internal class ThumbnailLoadCoordinator<T : Any>(
    private val source: ThumbnailSource<T>,
    private val cache: BoundedLruCache<ThumbnailCacheKey, T>,
) {
    suspend fun load(request: PhotoThumbnailRequest): ThumbnailResult<T> {
        currentCoroutineContext().ensureActive()
        val boundedRequest = request.bounded()
        val key = boundedRequest.cacheKey()
        cache[key]?.let { return ThumbnailResult.Ready(it, fromMemoryCache = true) }
        val loaded = source.load(boundedRequest)
        currentCoroutineContext().ensureActive()
        return when (loaded) {
            is ThumbnailSourceResult.Loaded -> {
                cache.put(key, loaded.value)
                ThumbnailResult.Ready(loaded.value, fromMemoryCache = false)
            }
            is ThumbnailSourceResult.Failed -> ThumbnailResult.Failed(loaded.reason)
        }
    }

    fun clearMemory() = cache.clear()

    fun trimMemory(targetBytes: Long) = cache.trimToWeight(targetBytes)
}
