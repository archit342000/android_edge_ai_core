package com.aanand.edgeaicore

import com.google.gson.JsonPrimitive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch

class ModelHostTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val registry = ModelRegistry(MemoryRegistryStore())
    private val plenty = MemoryReader { 64L * 1024 * 1024 * 1024 }

    private val chatFactories = mutableListOf<FakeEngineFactory>()
    private val embeddingFactories = mutableListOf<FakeEmbeddingFactory>()
    private var nextChat: () -> FakeEngineFactory = { FakeEngineFactory() }
    private var nextEmbedding: () -> FakeEmbeddingFactory = { FakeEmbeddingFactory() }

    private fun host(memory: MemoryReader = plenty) = ModelHost(
        registry, memory,
        chatFactory = { newManager(nextChat().also { chatFactories.add(it) }) },
        embeddingFactory = { EmbeddingModelManager(nextEmbedding().also { embeddingFactories.add(it) }) }
    ).also { it.pingAttempts = 1; it.gpuPingAttempts = 1 }

    private fun addChat(id: String = "chat", keep: Boolean = true): ModelEntry {
        val entry = chatEntry(id, path = tmp.newFile("$id.litertlm").absolutePath, keep = keep)
        registry.add(entry)
        return entry
    }

    private fun addEmbedding(id: String = "embed", dimension: Int = 4): ModelEntry {
        val entry = embeddingEntry(id, path = tmp.newFile("$id.litertlm").absolutePath, dimension = dimension, keep = true)
        registry.add(entry)
        return entry
    }

    private fun userMessage(text: String) = ChatMessage("user", JsonPrimitive(text))

    @Test
    fun theRouterOfAHostServesWhatTheHostHoldsAndRefusesTheRest() = runBlocking {
        val host = host()
        addChat("chat"); addEmbedding("embed")
        val router = ModelRouter.of(host)
        // known, not loaded yet: 503 without Retry-After
        val before = router.resolveChat("chat") as ModelRouter.Route.Refused
        assertEquals(503, before.status.value)
        assertFalse(before.retryAfter)
        host.load("chat", null)
        host.load("embed", null)
        val route = router.resolveChat("chat") as ModelRouter.Route.Chat
        assertSame(host.chatManager("chat"), route.manager)
        assertEquals(400, (router.resolveChat("embed") as ModelRouter.Route.Refused).status.value)
        assertEquals(404, (router.resolveChat("nope") as ModelRouter.Route.Refused).status.value)
        host.unload("chat")
        assertEquals(503, (router.resolveChat("chat") as ModelRouter.Route.Refused).status.value)
    }

    @Test
    fun aChatModelAndAnEmbeddingModelAreBothReady() = runBlocking {
        val host = host()
        addChat(); addEmbedding()
        host.load("chat", null)
        host.load("embed", null)
        assertEquals(listOf(EntryState.READY, EntryState.READY), registry.snapshot().map { it.state })
        assertNotNull(host.chatManager("chat"))
        assertEquals(4, host.embeddingManager("embed")?.dimension)
        assertSame(host.chatManager("chat"), host.primaryChat())
        assertEquals("chat", host.primaryChatEntry()?.id)
    }

    @Test
    fun aLoadedChatModelRefreshesItsInputsFromItsFile() = runBlocking {
        val host = host()
        addChat()
        host.load("chat", null)
        assertEquals(InputModes(text = true, image = true, audio = true), registry.get("chat")!!.inputs)
    }

    @Test
    fun anEmbeddingCallCompletesWhileAChatGenerationHoldsItsModelsLock() = runBlocking {
        val host = host()
        addChat(); addEmbedding()
        host.load("embed", null)
        // A chat engine whose reply never ends holds its own model's lock (its readiness ping would hang, so it is not loaded through the host).
        val chat = newManager(FakeEngineFactory(hangUntilCancelled = true))
        chat.loadModel(registry.get("chat")!!.path, "CPU")
        val generating = async(Dispatchers.IO) {
            chat.generateConversationResponseAsync(
                state = ConversationState("c", "t", ttlMs = 0), messages = listOf(userMessage("hi")),
                onToken = {}, onComplete = { _, _, _ -> }, onErrorCallback = {}
            )
        }
        Thread.sleep(300)
        assertTrue("the chat generation holds its lock", generating.isActive)
        val vectors = withTimeout(5_000) { host.embeddingManager("embed")!!.embed(listOf("hello")) }
        assertEquals(4, vectors.single().size)
        assertTrue("the generation is still running", generating.isActive)
        generating.cancel()
    }

    @Test
    fun aChatModelHoldingItsLockDoesNotStopAnotherChatModel() = runBlocking {
        val hanging = newManager(FakeEngineFactory(hangUntilCancelled = true))
        val free = newManager(FakeEngineFactory())
        hanging.loadModel(tmp.newFile("h.litertlm").absolutePath, "CPU")
        free.loadModel(tmp.newFile("f.litertlm").absolutePath, "CPU")
        val generating = async(Dispatchers.IO) {
            hanging.generateConversationResponseAsync(
                ConversationState("c1", "t", ttlMs = 0), listOf(userMessage("hi")), {}, { _, _, _ -> }, {}
            )
        }
        Thread.sleep(300)
        var text = ""
        withTimeout(5_000) {
            free.generateConversationResponseAsync(
                ConversationState("c2", "t", ttlMs = 0), listOf(userMessage("hi")), {}, { t, _, _ -> text = t }, { throw it }
            )
        }
        assertEquals("Hello", text)
        generating.cancel()
    }

    @Test
    fun aFailedModelIsFailedWithAReasonAndTheOthersKeepServing() = runBlocking {
        val host = host()
        addChat(); addEmbedding("embed-bad")
        nextEmbedding = { FakeEmbeddingFactory(failure = IllegalStateException("boom")) }
        host.load("chat", null)
        try {
            host.load("embed-bad", null)
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            // expected
        }
        val bad = registry.get("embed-bad")!!
        assertEquals(EntryState.FAILED, bad.state)
        assertNotNull(bad.failureReason)
        assertEquals(EntryState.READY, registry.get("chat")!!.state)
        assertNotNull(host.primaryChat())
        // A READY entry carries the backend its engine really runs on (the Models list says "Ready on <backend>").
        assertEquals(host.primaryChat()!!.activeBackend, registry.get("chat")!!.activeBackend)
        assertNull(host.embeddingManager("embed-bad"))
    }

    @Test
    fun aWrongVectorLengthMakesTheEmbeddingModelFailed() = runBlocking {
        val host = host()
        addEmbedding("e", dimension = 8)
        nextEmbedding = { FakeEmbeddingFactory(dimension = 4) }
        try {
            host.load("e", null)
            fail("expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals(EntryState.FAILED, registry.get("e")!!.state)
        }
    }

    @Test
    fun aMissingFileIsFailedWithAPlainReason() = runBlocking {
        val host = host()
        registry.add(chatEntry("gone", path = "/nope/gone.litertlm"))
        try {
            host.load("gone", null)
            fail("expected FileNotFoundException")
        } catch (e: java.io.FileNotFoundException) {
            assertEquals("The model file is missing", registry.get("gone")!!.failureReason)
        }
    }

    @Test
    fun aLoadWhenMemoryIsShortIsRefusedWithBothFiguresAndNothingIsUnloaded() = runBlocking {
        var free = plenty.availableBytes()
        val host = host { free }
        addChat(); addEmbedding()
        host.load("chat", null)
        free = 10L * 1024 * 1024
        try {
            host.load("embed", null)
            fail("expected MemoryShortException")
        } catch (e: MemoryShortException) {
            assertEquals(free, e.freeBytes)
            assertEquals(MemoryPolicy.neededBytes(registry.get("embed")!!), e.neededBytes)
        }
        val refused = registry.get("embed")!!
        assertEquals(EntryState.FAILED, refused.state)
        assertEquals(free, refused.refusedFreeBytes)
        assertEquals(MemoryPolicy.neededBytes(refused), refused.refusedNeededBytes)
        assertTrue(refused.failureReason!!.contains("free memory"))
        assertTrue(embeddingFactories.isEmpty())
        // the chat model is untouched
        assertEquals(EntryState.READY, registry.get("chat")!!.state)
        assertTrue(host.chatManager("chat")!!.isModelLoaded)
    }

    @Test
    fun unloadingWaitsForTheRequestInFlightThenClosesOnlyThatEngine() = runBlocking {
        val gate = CountDownLatch(1)
        nextEmbedding = { FakeEmbeddingFactory(gate = gate) }
        val host = host()
        addChat(); addEmbedding()
        host.load("chat", null)
        host.load("embed", null)
        val manager = host.embeddingManager("embed")!!
        val running = async(Dispatchers.IO) { manager.embed(listOf("a")) }
        Thread.sleep(200)
        val unloading = async(Dispatchers.IO) { host.unload("embed", waitMs = 10_000) }
        Thread.sleep(200)
        assertTrue("still loaded while the call runs", manager.isModelLoaded)
        assertEquals(EntryState.READY, registry.get("embed")!!.state)
        gate.countDown()
        running.await()
        withTimeout(5_000) { unloading.await() }
        assertFalse(manager.isModelLoaded)
        assertEquals(EntryState.UNLOADED, registry.get("embed")!!.state)
        assertTrue(registry.get("embed")!!.keepLoaded)
        assertTrue(host.chatManager("chat")!!.isModelLoaded)
        assertEquals(EntryState.READY, registry.get("chat")!!.state)
    }

    @Test
    fun aRemoveUnloadsFirstAndThenTakesTheEntryOut() = runBlocking {
        val host = host()
        addEmbedding()
        host.load("embed", null)
        val entry = host.remove("embed")
        assertEquals("embed", entry.id)
        assertNull(registry.get("embed"))
        assertTrue(embeddingFactories.single().engines.all { it.closed })
    }

    @Test
    fun anUnloadedModelCanBeLoadedAgain() = runBlocking {
        val host = host()
        addEmbedding()
        host.load("embed", null)
        host.unload("embed")
        host.load("embed", null)
        assertEquals(EntryState.READY, registry.get("embed")!!.state)
        assertEquals(2, embeddingFactories.size)
    }

    @Test
    fun theEmbeddingModelAloneIsNotAPrimaryChatModel() = runBlocking {
        val host = host()
        addEmbedding()
        host.load("embed", null)
        assertNull(host.primaryChat())
        assertTrue(host.anyReady())
        assertTrue(host.anyInUse())
    }

    @Test
    fun closeAllClosesEveryEngine() = runBlocking {
        val host = host()
        addChat(); addEmbedding()
        host.load("chat", null)
        host.load("embed", null)
        host.closeAll(1_000)
        assertFalse(host.chatManagers().isNotEmpty())
        assertTrue(embeddingFactories.single().engines.all { it.closed })
    }

    @Test
    fun aLoadThatTimesOutFailsThatModelAloneAndTheNextOneStillLoads() = runBlocking {
        val host = host().also { it.loadTimeoutMs = 50 }
        addEmbedding("slow"); addChat()
        nextEmbedding = { FakeEmbeddingFactory(createDelayMs = 400) }
        try {
            host.load("slow", null)
            fail("expected LoadTimeoutException")
        } catch (e: LoadTimeoutException) {
            // a failure of that model, not a cancellation of the caller
        }
        assertEquals(EntryState.FAILED, registry.get("slow")!!.state)
        assertEquals("Loading took too long", registry.get("slow")!!.failureReason)
        host.loadTimeoutMs = 10_000
        host.load("chat", null)
        assertEquals(EntryState.READY, registry.get("chat")!!.state)
    }

    @Test
    fun anUnloadDuringALoadWaitsForTheLoadAndThenUnloads() = runBlocking {
        val host = host()
        addEmbedding()
        nextEmbedding = { FakeEmbeddingFactory(createDelayMs = 300) }
        val loading = async(Dispatchers.IO) { host.load("embed", null) }
        Thread.sleep(100)
        val unloading = async(Dispatchers.IO) { host.unload("embed", waitMs = 5_000) }
        loading.await()
        withTimeout(5_000) { unloading.await() }
        assertEquals(EntryState.UNLOADED, registry.get("embed")!!.state)
        assertNull(host.embeddingManager("embed"))
        assertTrue(embeddingFactories.single().engines.all { it.closed })
    }

    @Test
    fun anEntryLeftReadyByAnEarlierServiceInstanceIsLoadedAgain() = runBlocking {
        val host = host()
        addEmbedding()
        registry.setState("embed", EntryState.READY)
        host.load("embed", null)
        assertEquals(1, embeddingFactories.size)
        assertNotNull(host.embeddingManager("embed"))
        assertNull("a ready entry with no engine is not a primary chat model", host.primaryChat())
    }

    @Test
    fun aMemoryRefusalReachesTheStatusLineWithBothFigures() = runBlocking {
        val host = host { 1024L }
        addEmbedding()
        try { host.load("embed", null); fail("expected MemoryShortException") } catch (e: MemoryShortException) { /* expected */ }
        val line = ModelLine.of(registry.get("embed")!!)
        assertEquals(1024L, line.freeBytes)
        assertEquals(MemoryPolicy.neededBytes(registry.get("embed")!!), line.neededBytes)
    }

    @Test
    fun readyModelsListsOnlyReadyModelsChatFirstThenEmbeddingEachById() = runBlocking {
        val host = host()
        addChat("zed"); addChat("alpha"); addChat("never-loaded"); addEmbedding("embed-b"); addEmbedding("embed-a")
        registry.add(chatEntry("loading", path = tmp.newFile("loading.litertlm").absolutePath))
        registry.setState("loading", EntryState.LOADING)
        for (id in listOf("zed", "alpha", "embed-b", "embed-a")) host.load(id, null)
        val listed = host.readyModels()
        assertEquals(listOf("alpha", "zed", "embed-a", "embed-b"), listed.map { it.id })
        assertEquals(listOf("chat", "chat", "embedding", "embedding"), listed.map { it.kind })
        assertEquals(listOf(4, 4), listed.drop(2).map { it.dimensions })
        assertTrue(listed.all { it.backend == "CPU" && it.created > 0 })
        assertEquals(host.embeddingManager("embed-a")!!.loadedAtSeconds, listed[2].created)
        assertEquals(listOf("text", "image", "audio"), listed[0].input_modalities)
        assertEquals(listOf("text"), listed[2].input_modalities)
    }

    @Test
    fun anUnloadedModelLeavesTheList() = runBlocking {
        val host = host()
        addChat(); addEmbedding()
        host.load("chat", null); host.load("embed", null)
        host.unload("chat")
        assertEquals(listOf("embed"), host.readyModels().map { it.id })
        host.unload("embed")
        assertTrue(host.readyModels().isEmpty())
    }
}
