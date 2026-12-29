package ta

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Runs [tick] every [intervalMs] until the calling coroutine is cancelled. A failed tick is skipped,
 * never fatal: the next one retries. Catches Throwable, not Exception, because on wasm a rejected
 * fetch surfaces as JsException - catching only Exception let a single network blip end the TA
 * dashboard's auto-refresh for good (#304).
 */
internal suspend fun pollEvery(intervalMs: Long, tick: suspend () -> Unit): Nothing {
    while (true) {
        try {
            tick()
        } catch (e: CancellationException) {
            throw e // leaving the screen must still stop the loop
        } catch (e: Throwable) {
            // Transient - retry on the next tick
        }
        delay(intervalMs)
    }
}
