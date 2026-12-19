package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProbeCallTest {
    @Test fun slowResolverCannotDelayAReplacementOrDeliverALateResult() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var delivered = false
        val old = async {
            awaitProbeCall {
                started.complete(Unit)
                gate.await(5, TimeUnit.SECONDS)
                finished.countDown()
            }
            delivered = true
        }
        try {
            withTimeout(2000) {
                started.await()
                old.cancelAndJoin()
                assertEquals(42, awaitProbeCall { 42 })
            }
        } finally {
            gate.countDown()
        }
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertFalse(delivered)
    }

    @Test fun timeoutDoesNotWaitForSynchronousCall() = runBlocking {
        val gate = CountDownLatch(1)
        try {
            val result = withTimeout(2000) {
                withTimeoutOrNull(100) { awaitProbeCall { gate.await(5, TimeUnit.SECONDS) } }
            }
            assertNull(result)
        } finally {
            gate.countDown()
        }
    }
}
