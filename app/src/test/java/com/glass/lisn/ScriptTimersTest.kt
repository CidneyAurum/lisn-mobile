package com.glass.lisn

import com.glass.lisn.engine.ScriptTimers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptTimersTest {
    @Test fun cancelBeforeAsynchronousWait() = runBlocking {
        val timers = ScriptTimers()
        val id = timers.create()
        timers.cancel(id)
        timers.cancel(id)
        withTimeout(2_000) { assertFalse(timers.awaitFire(id, 60_000)) }
    }

    @Test fun cancelDuringWaitDoesNotBlockOrCancelNeighbors() = runBlocking {
        val timers = ScriptTimers()
        val a = timers.create()
        val b = timers.create()
        assertNotEquals(a, b)
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { timers.awaitFire(a, 60_000) }
        timers.cancel(a)
        withTimeout(2_000) {
            assertFalse(waiting.await())
            assertTrue(timers.awaitFire(b, 15))
            assertFalse(timers.awaitFire(b, 0))
        }
    }

    @Test fun releasingOneHostLeavesOtherHostsAlone() = runBlocking {
        val first = ScriptTimers()
        val second = ScriptTimers()
        val id = second.create()
        val jobs = (1..6).map {
            val handle = first.create()
            async(start = CoroutineStart.UNDISPATCHED) { first.awaitFire(handle, 60_000) }
        }
        first.cancelAll()
        withTimeout(2_000) {
            jobs.forEach { assertFalse(it.await()) }
            assertTrue(second.awaitFire(id, 0))
        }
    }

    @Test fun callerCancellationDisposesPendingTimer() = runBlocking {
        val timers = ScriptTimers()
        val id = timers.create()
        val job = async(start = CoroutineStart.UNDISPATCHED) { timers.awaitFire(id, 60_000) }
        job.cancelAndJoin()
        assertFalse(timers.awaitFire(id, 0))
    }
}
