package dev.kyleporter.harnessremote.ui

import kotlinx.coroutines.CancellationException

/**
 * Like [runCatching], but never swallows coroutine cancellation. A composition-scoped coroutine
 * (rememberCoroutineScope) is cancelled with a CancellationException when its composable leaves
 * composition (or a LaunchedEffect restarts); plain runCatching caught it and handed its message
 * ("The coroutine scope left the composition") to UI error state, which surfaced as a bogus
 * snackbar. Rethrowing lets the cancellation end the coroutine the way it should.
 */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
