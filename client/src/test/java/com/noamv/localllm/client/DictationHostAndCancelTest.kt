package com.noamv.localllm.client

import com.noamv.localllm.client.v3.BoundServiceWork
import com.noamv.localllm.client.v3.isDictationHostTrusted
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationHostAndCancelTest {
    @Test
    fun theReleasedPackageNeedsItsPinnedSigner() {
        assertFalse(isDictationHostTrusted("com.noamv.localllm", { false }, { true }))
        assertTrue(isDictationHostTrusted("com.noamv.localllm", { true }, { false }))
    }

    @Test
    fun anotherPackageNeedsTheCallersSigner() {
        assertFalse(isDictationHostTrusted("example.other", { true }, { false }))
        assertTrue(isDictationHostTrusted("com.noamv.localllm.sandbox", { false }, { true }))
    }

    @Test
    fun cancellingTheCallerCancelsTheWorkOnTheService() = runBlocking {
        val work = BoundServiceWork()
        val started = CompletableDeferred<Unit>()
        val cancelSent = CompletableDeferred<Unit>()
        val caller = launch(Dispatchers.Default) {
            suspendCancellableCoroutine<Unit> { continuation ->
                work.cancelWith(continuation) {}
                work.start(continuation, {}) {
                    suspendCancellableCoroutine<Unit> { request ->
                        request.invokeOnCancellation { cancelSent.complete(Unit) }
                        started.complete(Unit)
                    }
                }
            }
        }
        started.await()

        caller.cancel()

        withTimeout(2_000) { cancelSent.await() }
    }
}
