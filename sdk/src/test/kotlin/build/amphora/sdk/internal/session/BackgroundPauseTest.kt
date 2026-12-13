package build.amphora.sdk.internal.session

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundPauseTest {
    @Test
    fun `foreground cancellation during STOP still resumes captured pids before completion`() = runBlocking {
        val pause = BackgroundPause()
        val stopped = CompletableDeferred<Unit>()
        val allowReturn = CountDownLatch(1)
        var resumed = emptySet<Int>()
        val job = launch {
            pause.hold(
                stop = {
                    stopped.complete(Unit)
                    check(allowReturn.await(5, TimeUnit.SECONDS))
                    setOf(41, 42)
                },
                resume = { resumed = it },
                paused = { error("must not commit cancelled pause") },
            )
        }
        withTimeout(5000) { stopped.await() }
        job.cancel()
        allowReturn.countDown()
        job.join()
        assertEquals(setOf(41, 42), resumed)
    }
}
