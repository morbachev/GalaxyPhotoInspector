package com.morbee.galaxyphotoinspector.data.concurrency

import android.os.CancellationSignal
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

/** Bridges coroutine cancellation to Android's signal at cancellation request time. */
internal suspend fun <T> executeCancellableContentResolverCall(
    executor: Executor,
    signal: CancellationSignal = CancellationSignal(),
    block: (signal: CancellationSignal, isCancelled: () -> Boolean) -> T,
): T {
    return executeCancellableBlocking(
        call = object : CancellableBlockingCall<T> {
            override fun execute(isCancelled: () -> Boolean): T = block(signal, isCancelled)

            override fun cancel() = signal.cancel()
        },
        executor = executor,
    )
}
