package com.morbee.galaxyphotoinspector.data.concurrency

import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

internal interface CancellableBlockingCall<T> {
    fun execute(isCancelled: () -> Boolean): T

    fun cancel()
}

internal suspend fun <T> executeCancellableBlocking(
    call: CancellableBlockingCall<T>,
    executor: Executor,
): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation {
        call.cancel()
    }

    try {
        executor.execute {
            if (!continuation.isActive) return@execute

            try {
                val result = call.execute { !continuation.isActive }
                continuation.resumeWith(Result.success(result))
            } catch (exception: CancellationException) {
                continuation.cancel(exception)
            } catch (throwable: Throwable) {
                continuation.resumeWith(Result.failure(throwable))
            }
        }
    } catch (throwable: Throwable) {
        continuation.resumeWith(Result.failure(throwable))
    }
}
