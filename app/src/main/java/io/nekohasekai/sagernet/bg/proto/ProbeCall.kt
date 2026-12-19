package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.ktx.runOnIoDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine

/** A synchronous DNS or service call can outlive its caller. It owns no UI or result writes. */
internal suspend fun <T> awaitProbeCall(call: () -> T): T = suspendCancellableCoroutine { continuation ->
    val worker = runOnIoDispatcher {
        if (continuation.isActive) continuation.resumeWith(runCatching(call))
    }
    continuation.invokeOnCancellation { worker.cancel() }
}
