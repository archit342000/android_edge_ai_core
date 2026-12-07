package com.aanand.edgeaicore

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ContextProbeRunnerTest {
    @Before
    fun reset() = ContextProbeStore.reset()

    private var calls = 0

    private fun runner(
        status: ServerStatus = ServerStatus.READY,
        loading: Boolean = false,
        probe: suspend (Int) -> ContextProbeResult = { ContextProbeResult(it, it, ProbeOutcome.LOADED) }
    ) = ContextProbeRunner({ calls++; probe(it) }, { status }, { loading })

    @Test
    fun anUnclaimedOrStaleTokenDoesNothingAndNeverCallsTheEngine() = runBlocking {
        assertNull(runner().run(5L, 4096))
        val old = requireNotNull(ContextProbeStore.tryBegin(1))
        ContextProbeStore.finish(old, ContextProbeResult(1, 1, ProbeOutcome.LOADED))
        assertNull(runner().run(old, 4096))
        assertEquals(0, calls)
        assertEquals(1, ContextProbeStore.last?.requested)
    }

    @Test
    fun aRefusalIsFiledForTheClaimWithoutCallingTheEngine() = runBlocking {
        val token = requireNotNull(ContextProbeStore.tryBegin(4096))
        val off = runner(status = ServerStatus.OFF).run(token, 4096)
        assertEquals(ProbeOutcome.REFUSED_NO_MODEL, off?.outcome)
        assertEquals(ProbeOutcome.REFUSED_NO_MODEL, ContextProbeStore.last?.outcome)
        val second = requireNotNull(ContextProbeStore.tryBegin(4096))
        assertEquals(ProbeOutcome.REFUSED_BUSY, runner(loading = true).run(second, 4096)?.outcome)
        assertEquals(0, calls)
        assertNull(ContextProbeStore.running)
    }

    @Test
    fun aNormalRunFilesTheEnginesResult() = runBlocking {
        val token = requireNotNull(ContextProbeStore.tryBegin(8192))
        val result = runner().run(token, 8192)
        assertEquals(ProbeOutcome.LOADED, result?.outcome)
        assertEquals(result, ContextProbeStore.last)
        assertNull(ContextProbeStore.running)
    }

    @Test
    fun anEngineRefusalFinishesOnlyThisRunsClaim() = runBlocking {
        val first = requireNotNull(ContextProbeStore.tryBegin(1))
        val runner = runner(probe = { _ ->
            // While the engine call runs, this claim is finished and a newer probe is claimed.
            ContextProbeStore.finish(first, ContextProbeResult(1, 1, ProbeOutcome.LOADED))
            ContextProbeStore.tryBegin(2)
            ContextProbeResult.refused(1, ProbeOutcome.REFUSED_BUSY)
        })
        runner.run(first, 1)
        assertEquals(2, ContextProbeStore.running)
    }

    @Test
    fun anExceptionFromTheEngineIsAFailedResult() = runBlocking {
        val token = requireNotNull(ContextProbeStore.tryBegin(4096))
        val result = runner(probe = { throw IllegalStateException("boom") }).run(token, 4096)
        assertEquals(ProbeOutcome.FAILED, result?.outcome)
        assertEquals(ProbeOutcome.FAILED, ContextProbeStore.last?.outcome)
        assertNull(ContextProbeStore.running)
    }

    @Test
    fun anErrorThatEscapesStillFreesTheSlot() = runBlocking {
        val token = requireNotNull(ContextProbeStore.tryBegin(4096))
        try {
            runner(probe = { throw OutOfMemoryError("native") }).run(token, 4096)
            fail("expected the error")
        } catch (e: OutOfMemoryError) {
            // expected
        }
        assertNull(ContextProbeStore.running)
    }

    @Test
    fun aCancellationFreesTheSlotWithoutAResultAndIsRethrown() = runBlocking {
        val token = requireNotNull(ContextProbeStore.tryBegin(4096))
        try {
            runner(probe = { throw CancellationException("stop") }).run(token, 4096)
            fail("expected the cancellation")
        } catch (e: CancellationException) {
            assertTrue(e.message == "stop")
        }
        assertNull(ContextProbeStore.running)
        assertNull(ContextProbeStore.last)
    }
}
