package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.Backend
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The context probe of [AiEngineManager]: it loads at a size, measures, and puts the previous engine back. */
class AiEngineManagerProbeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fixed4k = FULL_LLM.copy(maxContextTokens = 4096, dynamicContext = false)

    private fun modelFile(): String = tmp.newFile("model-${System.nanoTime()}.litertlm").absolutePath

    private fun manager(factory: FakeEngineFactory, capabilities: ModelCapabilities = FULL_LLM): AiEngineManager {
        val pss = intArrayOf(100_000, 300_000)
        var reads = 0
        return newManager(factory) { capabilities }.also {
            // The first read is the baseline, every later one the loaded engine.
            it.pssReaderKb = { pss[if (reads++ == 0) 0 else 1] }
        }
    }

    private suspend fun waitUntil(what: String, check: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (!check()) delay(5) }
    }

    private class RecordingGuard {
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val arm: (Int) -> Unit = { events.add("arm $it") }
        val disarm: () -> Unit = { events.add("disarm") }
    }

    @Test
    fun aProbeLoadsAtTheSizeMeasuresAndPutsTheOriginalEngineBack() = runBlocking {
        val factory = FakeEngineFactory()
        val manager = manager(factory)
        val path = modelFile()
        manager.loadModel(path, "CPU", "/cache", 2048, SpeculativeDecodingOption.DEFAULT)
        val before = requireNotNull(manager.loadedModel)

        val result = manager.probeContext(8192)

        assertEquals(ProbeOutcome.LOADED, result.outcome)
        assertEquals(8192, result.requested)
        assertEquals(8192, result.effective)
        assertFalse(result.clamped)
        assertTrue(result.restored)
        assertEquals(100_000, result.baselinePssKb)
        assertEquals(300_000, result.pssKb)
        assertEquals(195, result.deltaMb)
        assertEquals("CPU", result.backend)
        assertEquals(3, factory.configs.size)
        assertEquals(8192, factory.configs[1].maxNumTokens)
        assertEquals(2048, factory.configs[2].maxNumTokens)
        assertEquals(path, factory.configs[2].modelPath)
        assertEquals("/cache", factory.configs[1].cacheDir)
        assertEquals("/cache", factory.configs[2].cacheDir)
        assertTrue(factory.engines[0].closed)
        assertTrue(factory.engines[1].closed)
        assertFalse(factory.engines[2].closed)
        assertTrue(manager.isModelLoaded)
        assertEquals(before.id, manager.loadedModel?.id)
        assertEquals(2048, manager.effectiveMaxNumTokens)
        assertFalse(manager.probeInProgress)
        // The restore keeps "same request": a normal load of the same settings does nothing.
        manager.loadModel(path, "CPU", "/cache", 2048, SpeculativeDecodingOption.DEFAULT)
        assertEquals(3, factory.configs.size)
    }

    @Test
    fun aProbeThatFailsReportsFailedAndTheEngineIsRestored() = runBlocking {
        val factory = FakeEngineFactory(failOnCreation = setOf(2))
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU", null, 2048)

        val result = manager.probeContext(1_000_000)

        assertEquals(ProbeOutcome.FAILED, result.outcome)
        assertNull(result.effective)
        assertTrue(result.restored)
        assertEquals(3, factory.configs.size)
        assertTrue(manager.isModelLoaded)
        assertEquals(2048, manager.effectiveMaxNumTokens)
    }

    @Test
    fun aProbeNeverFallsBackToCpuWhileANormalLoadStillDoes() = runBlocking {
        val factory = FakeEngineFactory(failOnGpu = false, failOnCreation = setOf(2))
        val manager = manager(factory)
        manager.loadModel(modelFile(), "GPU")
        val result = manager.probeContext(65536)
        assertEquals(ProbeOutcome.FAILED, result.outcome)
        assertEquals(3, factory.configs.size)
        assertTrue(factory.configs.all { it.backend is Backend.GPU })
        assertEquals("GPU", manager.activeBackend)
    }

    @Test
    fun aProbeIsRefusedAtOnceWhileARequestHoldsTheEngineAndWorksAfterwards() = runBlocking {
        val factory = FakeEngineFactory(hangUntilCancelled = true)
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        val request = launch(Dispatchers.Default) {
            manager.generateConversationResponseAsync(
                ConversationState(conversationId = "busy", apiToken = "t", ttlMs = 0), listOf(ChatMessage("user", JsonPrimitive("hi"))),
                onToken = {}, onComplete = { _, _, _ -> }, onErrorCallback = {}
            )
        }
        waitUntil("request sent") { factory.engine.conversations.firstOrNull()?.sent == 1 }
        val guard = RecordingGuard()

        val refused = manager.probeContext(4096, guard.arm, guard.disarm)

        assertEquals(ProbeOutcome.REFUSED_BUSY, refused.outcome)
        assertEquals(1, factory.configs.size)
        assertTrue(guard.events.isEmpty())
        assertTrue(manager.isModelLoaded)
        request.cancelAndJoin()
        factory.engine.hangUntilCancelled = false
        assertEquals(ProbeOutcome.LOADED, manager.probeContext(4096).outcome)
    }

    @Test
    fun aProbeWithNoModelIsRefusedAndTouchesNothing() = runBlocking {
        val factory = FakeEngineFactory()
        val manager = manager(factory)
        val guard = RecordingGuard()
        val result = manager.probeContext(4096, guard.arm, guard.disarm)
        assertEquals(ProbeOutcome.REFUSED_NO_MODEL, result.outcome)
        assertTrue(factory.configs.isEmpty())
        assertTrue(guard.events.isEmpty())
    }

    @Test
    fun aSizeAboveAFixedModelsMaximumIsClampedLikeARealStartAndBothAreReported() = runBlocking {
        val factory = FakeEngineFactory()
        val manager = manager(factory, fixed4k)
        manager.loadModel(modelFile(), "CPU", null, 2048)
        val result = manager.probeContext(10_000)
        assertEquals(ProbeOutcome.LOADED, result.outcome)
        assertEquals(4096, result.effective)
        assertTrue(result.clamped)
        assertEquals(4096, factory.configs[1].maxNumTokens)
    }

    @Test
    fun aDynamicModelKeepsAProbeAboveItsDeclaredMaximum() = runBlocking {
        val factory = FakeEngineFactory()
        val manager = manager(factory, FULL_LLM.copy(maxContextTokens = 4096, dynamicContext = true))
        manager.loadModel(modelFile(), "CPU")
        val result = manager.probeContext(65536)
        assertEquals(65536, result.effective)
        assertFalse(result.clamped)
        // The model had no size set, so it runs at the dynamic default, and the restore gives it the same.
        assertEquals(ContextLimit.DYNAMIC_DEFAULT, factory.configs[0].maxNumTokens)
        assertEquals(ContextLimit.DYNAMIC_DEFAULT, factory.configs[2].maxNumTokens)
        assertEquals(ContextLimit.DYNAMIC_DEFAULT, manager.loadedModel?.contextLength)
    }

    @Test
    fun aFailedRestoreIsReportedWithNoRetryNoModelAndAFreeLock() = runBlocking {
        val factory = FakeEngineFactory(failOnCreation = setOf(3))
        val manager = manager(factory)
        val path = modelFile()
        manager.loadModel(path, "CPU")

        val result = manager.probeContext(4096)

        assertEquals(ProbeOutcome.LOADED, result.outcome)
        assertFalse(result.restored)
        assertEquals(3, factory.configs.size)
        assertFalse(manager.isModelLoaded)
        assertNull(manager.loadedModel)
        manager.loadModel(path, "CPU") // the lock is free and a start works
        assertTrue(manager.isModelLoaded)
    }

    @Test
    fun aStopDuringTheProbeLoadClosesTheProbeEngineRestoresNothingAndFreesTheLock() = runBlocking {
        lateinit var job: kotlinx.coroutines.Job
        val factory = FakeEngineFactory(onCreate = { number, _ -> if (number == 2) job.cancel() })
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        val guard = RecordingGuard()
        // LAZY: the callback reads `job`, so the job must be assigned before it can run
        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { manager.probeContext(4096, guard.arm, guard.disarm) }
        job.start()
        job.join()
        assertEquals(2, factory.configs.size)
        waitUntil("probe engine closed") { factory.engines[1].closed }
        assertFalse(manager.isModelLoaded)
        assertEquals(listOf("arm 4096", "disarm"), guard.events)
        assertFalse(manager.probeInProgress)
        assertEquals(ProbeOutcome.REFUSED_NO_MODEL, manager.probeContext(1).outcome) // the lock is free
    }

    @Test
    fun aStopDuringTheRestoreClosesTheRestoredEngineToo() = runBlocking {
        lateinit var job: kotlinx.coroutines.Job
        val factory = FakeEngineFactory(onCreate = { number, _ -> if (number == 3) job.cancel() })
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        job = launch(Dispatchers.Default, start = CoroutineStart.LAZY) { manager.probeContext(4096) }
        job.start()
        job.join()
        assertEquals(3, factory.configs.size)
        waitUntil("engines closed") { factory.engines.all { it.closed } }
        assertFalse(manager.isModelLoaded)
    }

    @Test
    fun aProbeCancelledBeforeItStartsLeavesTheRunningModelAlone() = runBlocking {
        val factory = FakeEngineFactory()
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        val job = async(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.LAZY) { manager.probeContext(4096) }
        job.cancel()
        try {
            job.await()
            fail("expected a cancellation")
        } catch (e: CancellationException) {
            // expected
        }
        assertEquals(1, factory.configs.size)
        assertTrue(manager.isModelLoaded)
    }

    @Test
    fun aModelThatFellBackToCpuIsRestoredOnCpuWithoutRetryingGpu() = runBlocking {
        val factory = FakeEngineFactory(failOnGpu = true)
        val manager = manager(factory)
        manager.loadModel(modelFile(), "GPU")
        assertTrue(manager.fellBackFromGpu)
        val before = factory.configs.size

        val result = manager.probeContext(4096)

        assertEquals(ProbeOutcome.LOADED, result.outcome)
        assertEquals("CPU", result.backend)
        assertEquals(before + 2, factory.configs.size)
        assertTrue(factory.configs.drop(before).all { it.backend is Backend.CPU })
        assertEquals("CPU", manager.activeBackend)
        assertTrue(manager.fellBackFromGpu)
    }

    @Test
    fun theGuardIsArmedOnceAndDisarmedOnceOnEveryPathBeforeTheLockIsFree() = runBlocking {
        for (failures in listOf(emptySet(), setOf(2), setOf(3))) {
            val factory = FakeEngineFactory(failOnCreation = failures)
            val manager = manager(factory)
            manager.loadModel(modelFile(), "CPU")
            val guard = RecordingGuard()
            manager.probeContext(4096, guard.arm, guard.disarm)
            assertEquals("failures=$failures", listOf("arm 4096", "disarm"), guard.events)
        }
        // Disarm runs while the lock is still held: nothing else can start between the probe and the disarm.
        val factory = FakeEngineFactory()
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        var busyDuringDisarm = false
        manager.probeContext(4096, disarmGuard = {
            busyDuringDisarm = runBlocking { manager.probeContext(1) }.outcome == ProbeOutcome.REFUSED_BUSY
        })
        assertTrue(busyDuringDisarm)
    }

    @Test
    fun probeInProgressIsTrueWhileTheProbeRunsAndFalseAfter() = runBlocking {
        val inside = CompletableDeferred<Boolean>()
        lateinit var manager: AiEngineManager
        val factory = FakeEngineFactory(onCreate = { number, _ -> if (number == 2) inside.complete(manager.probeInProgress) })
        manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        assertFalse(manager.probeInProgress)
        manager.probeContext(4096)
        assertTrue(inside.await())
        assertFalse(manager.probeInProgress)
    }

    @Test
    fun aLoadThatOutlastsTheTimeoutIsFailedTimeoutAndTheLateEngineIsClosedNotPublished() = runBlocking {
        val release = CountDownLatch(1)
        val factory = FakeEngineFactory(onCreate = { number, _ -> if (number == 2) release.await(10, TimeUnit.SECONDS) })
        val manager = manager(factory)
        manager.probeTimeoutMs = 100
        manager.loadModel(modelFile(), "CPU")

        val result = manager.probeContext(4096)

        assertEquals(ProbeOutcome.FAILED_TIMEOUT, result.outcome)
        assertTrue(result.restored)
        assertEquals(3, factory.configs.size)
        assertTrue(manager.isModelLoaded)
        release.countDown()
        waitUntil("late engine closed") { factory.engines[1].closed }
        assertFalse(factory.engines[2].closed)
        assertTrue(manager.isModelLoaded)
    }

    @Test
    fun closeWhenIdleDuringAProbeLeavesTheProbesEngineToTheProbe() = runBlocking {
        val inLoad = CountDownLatch(1)
        val release = CountDownLatch(1)
        val factory = FakeEngineFactory(onCreate = { number, _ ->
            if (number == 2) {
                inLoad.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        })
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        val probe = async(Dispatchers.Default) { manager.probeContext(4096) }
        withContext(Dispatchers.Default) { assertTrue(inLoad.await(5, TimeUnit.SECONDS)) }

        manager.closeWhenIdle(50)

        assertTrue(manager.probeInProgress)
        assertFalse(factory.engines[1].closed) // the probe's engine was not closed under it
        release.countDown()
        assertEquals(ProbeOutcome.LOADED, probe.await().outcome)
        assertTrue(manager.isModelLoaded)
    }

    @Test
    fun aStopDuringAProbeLoadThatCloseWhenIdleBackedOffFromLeavesNothingLoaded() = runBlocking {
        val inLoad = CountDownLatch(1)
        val release = CountDownLatch(1)
        val factory = FakeEngineFactory(onCreate = { number, _ ->
            if (number == 2) {
                inLoad.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        })
        val manager = manager(factory)
        manager.loadModel(modelFile(), "CPU")
        val probe = launch(Dispatchers.Default) { manager.probeContext(4096) }
        withContext(Dispatchers.Default) { assertTrue(inLoad.await(5, TimeUnit.SECONDS)) }
        probe.cancel() // what the service's onDestroy does first
        manager.closeWhenIdle(50)
        release.countDown()
        probe.join()
        // The abandoned load returns on its own thread; its engine is closed there, not published.
        waitUntil("engines closed") { factory.engines.all { it.closed } }
        assertFalse(manager.isModelLoaded)
        assertFalse(manager.probeInProgress)
    }
}
