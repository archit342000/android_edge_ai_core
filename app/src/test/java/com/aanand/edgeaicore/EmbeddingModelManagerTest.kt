package com.aanand.edgeaicore

import kotlinx.coroutines.async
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
    fun theLoadTimeIsTheClockAtLoadStaysTheSameAndGoesWithTheEngine() = runBlocking {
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
}
