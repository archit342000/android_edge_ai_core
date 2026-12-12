package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

class EmbeddingModelManagerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun entry(dimension: Int = 4, backend: String = "CPU") =
        embeddingEntry(path = tmp.newFile("e${System.nanoTime()}.litertlm").absolutePath, dimension = dimension).copy(backend = backend)

    @Test
    fun loadChecksTheVectorLengthAgainstTheDimension() = runBlocking {
        val manager = EmbeddingModelManager(FakeEmbeddingFactory(dimension = 4))
        manager.load(entry(dimension = 4), null)
        assertTrue(manager.isModelLoaded)
        assertEquals(4, manager.dimension)
        assertEquals(4, manager.embed(listOf("a", "b")).first().size)
    }

    @Test
    fun aWrongVectorLengthFailsTheLoadAndLeavesNothingLoaded() = runBlocking {
        val factory = FakeEmbeddingFactory(dimension = 4, returnedLength = 3)
        val manager = EmbeddingModelManager(factory)
        try {
            manager.load(entry(dimension = 4), null)
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertFalse(manager.isModelLoaded)
            assertTrue(factory.engines.all { it.closed })
        }
    }

    @Test
    fun aMissingFileIsReported() = runBlocking {
        val manager = EmbeddingModelManager(FakeEmbeddingFactory())
        try {
            manager.load(embeddingEntry(path = "/nope/missing.litertlm"), null)
            fail("expected FileNotFoundException")
        } catch (e: java.io.FileNotFoundException) {
            assertFalse(manager.isModelLoaded)
        }
    }

    @Test
    fun aGpuFailureRetriesOnCpu() = runBlocking {
        val factory = FakeEmbeddingFactory(failOnGpu = true)
        val manager = EmbeddingModelManager(factory)
        manager.load(entry(backend = "GPU"), null)
        assertEquals(listOf("GPU", "CPU"), factory.requests.map { it.backend })
        assertEquals("CPU", manager.activeBackend)
        assertTrue(manager.fellBackFromGpu)
    }

    @Test
    fun aCpuFailureIsNotRetried() = runBlocking {
        val factory = FakeEmbeddingFactory(failure = IllegalStateException("boom"))
        val manager = EmbeddingModelManager(factory)
        try {
            manager.load(entry(backend = "CPU"), null)
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals(1, factory.requests.size)
            assertNull(manager.activeBackend)
        }
    }

    @Test
    fun embeddingWithNothingLoadedIsRefused() = runBlocking {
        try {
            EmbeddingModelManager(FakeEmbeddingFactory()).embed(listOf("x"))
            fail("expected ModelNotLoadedException")
        } catch (e: ModelNotLoadedException) {
            // expected
        }
    }

    @Test
    fun visionAndAudioBackendsAreRequestedOnlyForModelsWithThoseInputs() = runBlocking {
        val factory = FakeEmbeddingFactory()
        val manager = EmbeddingModelManager(factory)
        manager.load(entry(), null)
        assertFalse(factory.requests.last().vision || factory.requests.last().audio)
        manager.load(entry().copy(inputs = InputModes(text = true, image = true, audio = true)), null)
        assertTrue(factory.requests.last().vision && factory.requests.last().audio)
    }

    @Test
    fun moreThanTheCapOfHeldCallsIsRefusedAtOnce() = runBlocking {
        val gate = CountDownLatch(1)
        val manager = EmbeddingModelManager(FakeEmbeddingFactory(gate = gate))
        manager.maxHeldRequests = 2
        manager.load(entry(), null)
        val first = async(kotlinx.coroutines.Dispatchers.IO) { manager.embed(listOf("a")) }
        val second = async(kotlinx.coroutines.Dispatchers.IO) { manager.embed(listOf("b")) }
        Thread.sleep(200)
        try {
            manager.embed(listOf("c"))
            fail("expected EngineBusyException")
        } catch (e: EngineBusyException) {
            // the third call is refused while two are held
        }
        gate.countDown()
        assertEquals(1, first.await().size)
        assertEquals(1, second.await().size)
    }

    @Test
    fun aCallThatWaitsTooLongForTheLockIsBusy() = runBlocking {
        val gate = CountDownLatch(1)
        val manager = EmbeddingModelManager(FakeEmbeddingFactory(gate = gate))
        manager.queueWaitMs = 100
        manager.load(entry(), null)
        val running = async(kotlinx.coroutines.Dispatchers.IO) { manager.embed(listOf("a")) }
        Thread.sleep(200)
        try {
            manager.embed(listOf("b"))
            fail("expected EngineBusyException")
        } catch (e: EngineBusyException) {
            // expected
        }
        gate.countDown()
        running.await()
        Unit
    }

    @Test
    fun closeWhenIdleWaitsForTheCallInFlightThenClosesTheEngine() = runBlocking {
        val gate = CountDownLatch(1)
        val factory = FakeEmbeddingFactory(gate = gate)
        val manager = EmbeddingModelManager(factory)
        manager.load(entry(), null)
        val running = async(kotlinx.coroutines.Dispatchers.IO) { manager.embed(listOf("a")) }
        Thread.sleep(200)
        val closing = async(kotlinx.coroutines.Dispatchers.IO) { manager.closeWhenIdle(10_000) }
        Thread.sleep(200)
        assertTrue("the engine stays open while a call runs", manager.isModelLoaded)
        gate.countDown()
        assertEquals(1, running.await().size)
        withTimeout(5_000) { closing.await() }
        assertFalse(manager.isModelLoaded)
        assertTrue(factory.engines.all { it.closed })
    }

    @Test
    fun loadedAtSecondsIsFixedAtLoadAndClearedOnClose() = runBlocking {
        val manager = EmbeddingModelManager(FakeEmbeddingFactory(dimension = 4))
        assertNull(manager.loadedAtSeconds)
        var now = 1_000L
        manager.clock = { now }
        manager.load(entry(dimension = 4), null)
        now = 2_000L
        assertEquals(1_000L, manager.loadedAtSeconds)
        manager.close()
        assertNull(manager.loadedAtSeconds)
    }

    /** An engine that takes parts: records each item list it gets and answers one 4-value vector per item. */
    private class PartsEngine : EmbeddingModelEngine {
        val received = java.util.concurrent.CopyOnWriteArrayList<List<List<InputData>>>()
        override fun embed(items: List<String>, options: EmbeddingRequestOptions) = items.map { FloatArray(4) { 0.5f } }
        override fun embedParts(items: List<List<InputData>>, options: EmbeddingRequestOptions): List<FloatArray> {
            received.add(items)
            return items.map { FloatArray(4) { 0.5f } }
        }
        override fun close() = Unit
    }

    @Test
    fun embedPartsHandsTheItemsToTheEngineInOrderInOneCall() = runBlocking {
        val engine = PartsEngine()
        val manager = EmbeddingModelManager { engine }
        manager.load(entry(), null)
        val items = listOf(listOf<InputData>(InputData.Text("a cat"), InputData.Image(byteArrayOf(1))), listOf(InputData.Audio(byteArrayOf(2))))
        assertEquals(2, manager.embedParts(items).size)
        assertEquals(1, engine.received.size)
        assertTrue(engine.received[0][0][0] is InputData.Text && engine.received[0][0][1] is InputData.Image)
        assertTrue(engine.received[0][1][0] is InputData.Audio)
    }

    @Test
    fun embedPartsWithNothingLoadedIsRefusedAndSharesTheHeldCap() = runBlocking {
        val unloaded = EmbeddingModelManager(FakeEmbeddingFactory())
        try {
            unloaded.embedParts(listOf(listOf(InputData.Text("x"))))
            fail("expected ModelNotLoadedException")
        } catch (e: ModelNotLoadedException) {
            // expected
        }
        val manager = EmbeddingModelManager { PartsEngine() }
        manager.load(entry(), null)
        manager.maxHeldRequests = 0
        try {
            manager.embedParts(listOf(listOf(InputData.Text("x"))))
            fail("expected EngineBusyException")
        } catch (e: EngineBusyException) {
            // expected: the same cap as embed
        }
    }

    private fun group(index: Int, text: String, options: EmbeddingRequestOptions = EmbeddingRequestOptions(), log: MutableList<String>? = null) =
        EmbeddingCallGroup(listOf(index), options) {
            log?.add("make $text")
            listOf(listOf<InputData>(InputData.Text(text)))
        }

    @Test
    fun embedGroupsRunsTheGroupsInOrderUnderOneLockHoldAndOneHeldCall() = runBlocking {
        val log = java.util.concurrent.CopyOnWriteArrayList<String>()
        val engine = object : EmbeddingModelEngine {
            override fun embed(items: List<String>, options: EmbeddingRequestOptions) = items.map { FloatArray(4) { 0.5f } }
            override fun embedParts(items: List<List<InputData>>, options: EmbeddingRequestOptions): List<FloatArray> {
                log.add("embed ${(items[0][0] as InputData.Text).text} tokens=${options.visionTokensPerImage}")
                return items.map { FloatArray(4) { 0.5f } }
            }
            override fun close() = Unit
        }
        val manager = EmbeddingModelManager { engine }
        manager.load(entry(), null)
        manager.maxHeldRequests = 1
        val results = manager.embedGroups(listOf(group(0, "a", log = log), group(1, "b", EmbeddingRequestOptions(visionTokensPerImage = 32), log)))
        assertEquals(listOf(1, 1), results.map { it.size })
        // each group is made just before it runs, in order
        assertEquals(listOf("make a", "embed a tokens=null", "make b", "embed b tokens=32"), log.toList().filterNot { it == "embed Hello tokens=null" })
        // the held slot was released: a second call with the cap at 1 is not refused
        assertEquals(1, manager.embedGroups(listOf(group(0, "c"))).size)
    }

    @Test
    fun embedGroupsStopsBeforeTheNextGroupWhenTheCallerIsCancelled() = runBlocking {
        val manager = EmbeddingModelManager { PartsEngine() }
        manager.load(entry(), null)
        val made = java.util.concurrent.CopyOnWriteArrayList<String>()
        val inFirst = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val first = EmbeddingCallGroup(listOf(0), EmbeddingRequestOptions()) {
            made.add("first")
            inFirst.countDown()
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            listOf(listOf<InputData>(InputData.Text("a")))
        }
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { manager.embedGroups(listOf(first, group(1, "b", log = made))) }
        inFirst.await(10, java.util.concurrent.TimeUnit.SECONDS)
        job.cancel()
        release.countDown()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(listOf("first"), made.toList())
    }

    @Test
    fun embedGroupsWithNothingLoadedIsRefused() = runBlocking {
        try {
            EmbeddingModelManager(FakeEmbeddingFactory()).embedGroups(listOf(group(0, "x")))
            fail("expected ModelNotLoadedException")
        } catch (e: ModelNotLoadedException) {
            // expected
        }
    }
}
