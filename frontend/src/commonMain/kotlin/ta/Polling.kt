package ta

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Runs [tick] every [intervalMs] until the calling coroutine is cancelled. A failed tick is skipped,
 * never fatal: the next one retries. Catches Throwable, not Exception, because on wasm a rejected
 * fetch surfaces as JsException - catching only Exception let a single network blip end the TA
 * dashboard's auto-refresh for good (#304). [name] identifies the loop in the debug log.
 */
internal suspend fun pollEvery(name: String, intervalMs: Long, tick: suspend () -> Unit): Nothing {
    while (true) {
        try {
            tick()
        } catch (e: CancellationException) {
            throw e // leaving the screen must still stop the loop
        } catch (e: Throwable) {
            println("[Poll] $name tick failed, retrying in ${intervalMs}ms: ${e.message}")
        }
        delay(intervalMs)
    }
}
