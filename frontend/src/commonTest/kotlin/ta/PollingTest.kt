package ta

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PollingTest {

    // Stands in for wasm's JsException: a Throwable that is not an Exception.
    private class NotAnException : Throwable()

    @Test
    fun `a tick failing with a non-Exception throwable does not stop later ticks`() = runTest {
        var ticks = 0
        val job = launch {
            pollEvery("test", 1_000) {
                ticks++
                if (ticks == 1) throw NotAnException()
            }
        }

        runCurrent()
        advanceTimeBy(2_500)

        assertEquals(3, ticks)
        job.cancel()
    }

    @Test
    fun `cancelling the caller stops the loop`() = runTest {
        var ticks = 0
        val job = launch { pollEvery("test", 1_000) { ticks++ } }

        runCurrent()
        job.cancel()
        advanceTimeBy(5_000)

        assertEquals(1, ticks)
        assertTrue(job.isCancelled)
    }
}
