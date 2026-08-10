package com.morbee.galaxyphotoinspector.data.concurrency

import java.util.concurrent.Executor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CancellableBlockingCallTest {
    @Test
    fun completedCallReturnsItsValue() = runTest {
        val call = FakeCall()

        val result = executeCancellableBlocking(call, Executor(Runnable::run))

        assertEquals(42, result)
    }

    @Test
    fun cancellingCoroutineCancelsPendingPlatformRequest() = runTest {
        val executor = CapturingExecutor()
        val call = FakeCall()
        val deferred = async {
            executeCancellableBlocking(call, executor)
        }
        runCurrent()

        deferred.cancel()
        runCurrent()

        assertTrue(call.cancelled)
        executor.runPending()
        assertTrue(deferred.isCancelled)
    }

    private class FakeCall : CancellableBlockingCall<Int> {
        var cancelled = false
            private set

        override fun execute(isCancelled: () -> Boolean): Int = 42

        override fun cancel() {
            cancelled = true
        }
    }

    private class CapturingExecutor : Executor {
        private var pending: Runnable? = null

        override fun execute(command: Runnable) {
            check(pending == null)
            pending = command
        }

        fun runPending() {
            pending?.run()
            pending = null
        }
    }
}
