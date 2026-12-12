package com.aanand.edgeaicore

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenAIServerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val validToken = "good-token"

    private fun loadedManager(): AiEngineManager {
        val manager = newManager(FakeEngineFactory(chunks = listOf("po", "ng")))
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        return manager
    }

    /** A model file named `model.litertlm`, so the model's id is `model`; each call gets its own folder. */
    private fun modelFile(): String = java.io.File(tmp.newFolder(), "model.litertlm").also { it.createNewFile() }.absolutePath

    private fun server(manager: AiEngineManager) = OpenAIServer(manager) { it == validToken }

    private fun entry(id: String, kind: EntryKind = EntryKind.CHAT, state: EntryState = EntryState.READY) =
        ModelEntry(id = id, kind = kind, path = "", sizeBytes = 0, state = state)

    /** A server over [entries] (the router's registry) and the chat managers by id, for what the one-manager server cannot say. */
    private fun routedServer(entries: List<ModelEntry>, managers: Map<String, AiEngineManager> = emptyMap()): OpenAIServer {
        val router = ModelRouter({ id -> entries.firstOrNull { it.id == id } }, { id -> managers[id] })
        return OpenAIServer(chatSource = { managers.values.firstOrNull() ?: AiEngineManager(FakeEngineFactory()) }, router = router, isValidToken = { it == validToken })
    }

    private fun withRoutedServer(server: OpenAIServer, block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { with(server) { module() } }
        block()
    }

    private fun withServer(manager: AiEngineManager, configure: OpenAIServer.() -> Unit = {}, block: suspend ApplicationTestBuilder.() -> Unit) {
        val server = server(manager).also(configure)
        testApplication {
            application { with(server) { module() } }
            block()
        }
    }

    /** Asserts [text] is exactly OpenAI's `{"error":{message,type,code,param}}` with a null `param`; [message] null skips the text check. */
    private fun assertError(text: String, type: String, code: String, message: String?, param: String? = null) {
        val root = com.google.gson.JsonParser.parseString(text).asJsonObject
        assertEquals(text, setOf("error"), root.keySet())
        val error = root["error"].asJsonObject
        assertEquals(text, listOf("message", "type", "code", "param"), error.keySet().toList())
        assertEquals(text, type, error["type"].asString)
        assertEquals(text, code, error["code"].asString)
        if (param == null) assertTrue(text, error["param"].isJsonNull) else assertEquals(text, param, error["param"].asString)
        if (message != null) assertEquals(text, message, error["message"].asString)
    }

    private fun assertError(text: String, detail: ErrorDetail) = assertError(text, detail.type, detail.code, detail.message)

    private val chatBody = """{"model":"model","messages":[{"role":"user","content":"ping"}]}"""
    private val streamBody = """{"model":"model","stream":true,"messages":[{"role":"user","content":"ping"}]}"""

    @Test
    fun requestsWithoutValidTokenAreRejected() = withServer(newManager(FakeEngineFactory())) {
        for (path in listOf("/v1/health", "/health", "/v1/load", "/v1/models")) {
            val response = client.get(path)
            assertEquals(path, HttpStatusCode.Unauthorized, response.status)
            assertError(response.bodyAsText(), ErrorDetail.INVALID_API_KEY)
        }
        val chat = client.post("/v1/chat/completions") {
            header(HttpHeaders.ContentType, "application/json")
            setBody(chatBody)
        }
        assertEquals(HttpStatusCode.Unauthorized, chat.status)
        assertError(chat.bodyAsText(), ErrorDetail.INVALID_API_KEY)
        val wrong = client.get("/v1/health") { header(HttpHeaders.Authorization, "Bearer nope") }
        assertEquals(HttpStatusCode.Unauthorized, wrong.status)
        assertError(wrong.bodyAsText(), ErrorDetail.INVALID_API_KEY)
    }

    @Test
    fun healthIs503BeforeLoadAnd200After() {
        withServer(newManager(FakeEngineFactory())) {
            val auth = { b: io.ktor.client.request.HttpRequestBuilder -> b.header(HttpHeaders.Authorization, "Bearer $validToken") }
            for (path in listOf("/v1/health", "/health", "/v1/load")) {
                val response = client.get(path, auth)
                assertEquals(path, HttpStatusCode.ServiceUnavailable, response.status)
                assertError(response.bodyAsText(), ErrorDetail.MODEL_NOT_LOADED)
            }
        }
        withServer(loadedManager()) {
            val auth = { b: io.ktor.client.request.HttpRequestBuilder -> b.header(HttpHeaders.Authorization, "Bearer $validToken") }
            val v1 = client.get("/v1/health", auth)
            assertEquals(HttpStatusCode.OK, v1.status)
            // 4.0.0 break: the health answer is the status alone, no backend
            assertEquals("""{"status":"ok"}""", v1.bodyAsText().replace(Regex("\\s"), ""))
            val root = client.get("/health", auth)
            assertEquals(HttpStatusCode.OK, root.status)
            assertEquals("""{"status":"ok"}""", root.bodyAsText().replace(Regex("\\s"), ""))
        }
    }

    @Test
    fun loadReportsActiveRequestsWhenModelLoaded() = withServer(loadedManager()) {
        val response = client.get("/v1/load") { header(HttpHeaders.Authorization, "Bearer $validToken") }
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("""{"load":0,"models":{"model":0}}""", response.bodyAsText().replace(Regex("\\s"), ""))
    }

    private fun serverWithReady(manager: AiEngineManager, ready: () -> List<String>) =
        OpenAIServer(chatSource = { manager }, readyModels = ready) { it == validToken }

    private fun withReady(manager: AiEngineManager, ready: () -> List<String>, block: suspend ApplicationTestBuilder.() -> Unit) {
        val server = serverWithReady(manager, ready)
        testApplication {
            application { with(server) { module() } }
            block()
        }
    }

    private suspend fun ApplicationTestBuilder.get(path: String) =
        client.get(path) { header(HttpHeaders.Authorization, "Bearer $validToken") }

    @Test
    fun healthIs200WithoutABackendWhenOneModelIsReadyAndAnotherIsLoading() {
        // The registry lists only the READY entries: the one that is still loading is not among them.
        withReady(newManager(FakeEngineFactory()), { listOf("embeddinggemma-2-740m") }) {
            for (path in listOf("/v1/health", "/health")) {
                val response = get(path)
                assertEquals(path, HttpStatusCode.OK, response.status)
                assertEquals(path, """{"status":"ok"}""", response.bodyAsText().replace(Regex("\\s"), ""))
            }
        }
    }

    @Test
    fun healthAndLoadAre503WhenNoModelIsReady() {
        withReady(loadedManager(), { emptyList() }) {
            for (path in listOf("/v1/health", "/health", "/v1/load")) {
                val response = get(path)
                assertEquals(path, HttpStatusCode.ServiceUnavailable, response.status)
                assertError(response.bodyAsText(), ErrorDetail.MODEL_NOT_LOADED)
            }
        }
    }

    @Test
    fun loadListsEveryReadyModelAndSkipsOneThatIsNotReady() {
        val ready = java.util.concurrent.atomic.AtomicReference(listOf("a", "b"))
        withReady(loadedManager(), { ready.get() }) {
            assertEquals("""{"load":0,"models":{"a":0,"b":0}}""", get("/v1/load").bodyAsText().replace(Regex("\\s"), ""))
            ready.set(listOf("b"))
            assertEquals("""{"load":0,"models":{"b":0}}""", get("/v1/load").bodyAsText().replace(Regex("\\s"), ""))
        }
    }

    @Test
    fun loadCountsARequestHeldForModelAAndNoneForB() {
        val factory = FakeEngineFactory(hangUntilCancelled = true)
        val manager = newManager(factory)
        runBlocking { manager.loadModel(tmp.newFile("model-a.litertlm").absolutePath, "CPU") }
        withReady(manager, { listOf("model-a", "model-b") }) {
            val held = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
                client.post("/v1/chat/completions") {
                    header(HttpHeaders.Authorization, "Bearer $validToken")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody(chatBody.replace("\"model\":\"model\"", "\"model\":\"model-a\""))
                }
            }
            val expected = """{"load":1,"models":{"model-a":1,"model-b":0}}"""
            var text = ""
            var attempts = 0
            while (text != expected && attempts++ < 200) {
                text = get("/v1/load").bodyAsText().replace(Regex("\\s"), "")
                if (text != expected) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(20) }
            }
            assertEquals(expected, text)
            // The count rises when the request starts; wait until the engine holds the prompt before cancelling it.
            attempts = 0
            while (factory.engine.conversations.firstOrNull()?.sent != 1 && attempts++ < 200) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(20) }
            }
            factory.engine.conversations[0].cancelProcess()
            held.await()
            awaitLoadZero()
        }
    }

    @Test
    fun loadCountsAnEmbeddingRequestHeldForItsModelAndReleasesIt() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val manager = EmbeddingModelManager(FakeEmbeddingFactory(gate = gate))
        val embedEntry = embeddingEntry("embed-a", tmp.newFile("embed-a.litertlm").absolutePath)
        runBlocking { manager.load(embedEntry, null) }
        val router = ModelRouter({ id -> embedEntry.takeIf { it.id == id }?.copy(state = EntryState.READY) }, { null }, { id -> manager.takeIf { id == "embed-a" } })
        val server = OpenAIServer(chatSource = { newManager(FakeEngineFactory()) }, router = router, readyModels = { listOf("embed-a", "embed-b") }) { it == validToken }
        withRoutedServer(server) {
            val held = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
                client.post("/v1/embeddings") {
                    header(HttpHeaders.Authorization, "Bearer $validToken")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody("""{"model":"embed-a","input":"hello"}""")
                }
            }
            val expected = """{"load":1,"models":{"embed-a":1,"embed-b":0}}"""
            var text = ""
            var attempts = 0
            while (text != expected && attempts++ < 200) {
                text = get("/v1/load").bodyAsText().replace(Regex("\\s"), "")
                if (text != expected) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(20) }
            }
            assertEquals(expected, text)
            gate.countDown()
            assertEquals(HttpStatusCode.OK, held.await().status)
            awaitLoadZero()
            assertEquals("""{"load":0,"models":{"embed-a":0,"embed-b":0}}""", get("/v1/load").bodyAsText().replace(Regex("\\s"), ""))
        }
    }

    @Test
    fun loadReleasesAnEmbeddingRequestThatFails() {
        val engine = ShapedEmbeddingEngine(failure = { items -> if (items.any { it == "boom" }) IllegalStateException("engine") else null })
        val manager = EmbeddingModelManager { engine }
        val embedEntry = embeddingEntry("embed-a", tmp.newFile("embed-a2.litertlm").absolutePath, dimension = 8)
        runBlocking { manager.load(embedEntry, null) }
        val router = ModelRouter({ id -> embedEntry.takeIf { it.id == id }?.copy(state = EntryState.READY) }, { null }, { id -> manager.takeIf { id == "embed-a" } })
        val server = OpenAIServer(chatSource = { newManager(FakeEngineFactory()) }, router = router, readyModels = { listOf("embed-a") }) { it == validToken }
        withRoutedServer(server) {
            val failed = client.post("/v1/embeddings") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody("""{"model":"embed-a","input":"boom"}""")
            }
            assertTrue(failed.status.value >= 500)
            awaitLoadZero()
            assertEquals("""{"load":0,"models":{"embed-a":0}}""", get("/v1/load").bodyAsText().replace(Regex("\\s"), ""))
        }
    }

    @Test
    fun loadReleasesAnEmbeddingRequestWhoseClientLeaves() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val manager = EmbeddingModelManager { ShapedEmbeddingEngine(dimension = 8, gate = gate) }
        val embedEntry = embeddingEntry("embed-a", tmp.newFile("embed-a3.litertlm").absolutePath, dimension = 8)
        runBlocking { manager.load(embedEntry, null) }
        val router = ModelRouter({ id -> embedEntry.takeIf { it.id == id }?.copy(state = EntryState.READY) }, { null }, { id -> manager.takeIf { id == "embed-a" } })
        val leave = java.util.concurrent.atomic.AtomicReference<(() -> Unit)?>(null)
        val server = OpenAIServer(
            chatSource = { newManager(FakeEngineFactory()) }, router = router, readyModels = { listOf("embed-a") },
            onClientGone = { _, onGone -> leave.set(onGone); null }
        ) { it == validToken }
        withRoutedServer(server) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).async {
                client.post("/v1/embeddings") {
                    header(HttpHeaders.Authorization, "Bearer $validToken")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody("""{"model":"embed-a","input":"hello"}""")
                }
            }
            var attempts = 0
            while (leave.get() == null && attempts++ < 200) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(20) }
            }
            leave.get()!!.invoke()
            gate.countDown()
            awaitLoadZero()
            assertEquals("""{"load":0,"models":{"embed-a":0}}""", get("/v1/load").bodyAsText().replace(Regex("\\s"), ""))
        }
    }

    @Test
    fun nonStreamingChatReturnsReply() = withServer(loadedManager()) {
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(chatBody)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val text = response.bodyAsText()
        assertTrue(text, text.contains("pong"))
        assertTrue(text, text.contains("\"stop\""))
    }

    @Test
    fun streamingChatEndsWithDone() = withServer(loadedManager()) {
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(streamBody)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        val text = response.bodyAsText()
        assertTrue(text, text.contains("\"po\""))
        assertTrue(text, text.trimEnd().endsWith("data: [DONE]"))
    }

    @Test
    fun unparsableBodyReturns400() = withServer(loadedManager()) {
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody("not json")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    private suspend fun ApplicationTestBuilder.loadCount(): String =
        client.get("/v1/load") { header(HttpHeaders.Authorization, "Bearer $validToken") }
            .bodyAsText().replace(" ", "")

    /** The route decrements the counter after the response is sent, so poll (bounded) instead of reading once. */
    private suspend fun ApplicationTestBuilder.awaitLoadZero() {
        var text = loadCount()
        var attempts = 0
        while (!text.contains("\"load\":0,") && attempts++ < 100) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { kotlinx.coroutines.delay(20) }
            text = loadCount()
        }
        assertTrue(text, text.contains("\"load\":0,"))
    }

    @Test
    fun loadReturnsToZeroAfterStreamingAndBadRequests() = withServer(loadedManager()) {
        client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(streamBody)
        }.bodyAsText()
        client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody("not json")
        }.bodyAsText()
        client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(chatBody)
        }.bodyAsText()
        awaitLoadZero()
    }

    @Test
    fun aFailedWriteCancelsTheGenerationJob() = runBlocking {
        val channel = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val job = kotlinx.coroutines.Job()
        channel.trySend("one")
        channel.trySend("two")
        val written = mutableListOf<String>()
        OpenAIServer.forwardChunks(channel, job) { msg ->
            if (written.size == 1) throw java.io.IOException("Broken pipe")
            written.add(msg)
        }
        assertEquals(listOf("one"), written)
        assertTrue(job.isCancelled)
    }

    @Test
    fun aClosedChannelFailureCancelsTheJobAndRethrows() = runBlocking {
        val channel = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val job = kotlinx.coroutines.Job()
        channel.trySend("one")
        try {
            OpenAIServer.forwardChunks(channel, job) { throw kotlinx.coroutines.CancellationException("closed") }
            org.junit.Assert.fail("expected CancellationException")
        } catch (e: kotlinx.coroutines.CancellationException) {
            assertTrue(job.isCancelled)
        }
    }

    @Test
    fun aHealthyStreamIsForwardedInOrderAndDoesNotCancelTheJob() = runBlocking {
        val channel = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val job = kotlinx.coroutines.Job()
        channel.trySend("a"); channel.trySend("b"); channel.close()
        val written = mutableListOf<String>()
        OpenAIServer.forwardChunks(channel, job) { written.add(it) }
        assertEquals(listOf("a", "b"), written)
        assertTrue(!job.isCancelled)
    }

    @Test
    fun aDroppedStreamCancelsTheEngineAndFreesTheLock() = runBlocking {
        val factory = FakeEngineFactory(hangUntilCancelled = true)
        val manager = newManager(factory)
        manager.loadModel(modelFile(), "CPU")
        val channel = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val state = ConversationState(conversationId = "c1", apiToken = "t", ttlMs = 0)
        val message = ChatMessage("user", com.google.gson.JsonPrimitive("hi"))

        kotlinx.coroutines.coroutineScope {
            val job = launch(kotlinx.coroutines.Dispatchers.Default) {
                manager.generateConversationResponseAsync(state, listOf(message), { channel.trySend(it) }, { _, _, _ -> }, {})
            }
            kotlinx.coroutines.withTimeout(5_000) {
                while (factory.engine.conversations.firstOrNull()?.sent != 1) kotlinx.coroutines.delay(5)
            }
            channel.trySend("first token")
            // The client has gone: the first write fails.
            OpenAIServer.forwardChunks(channel, job) { throw java.io.IOException("Broken pipe") }
            job.join()
        }

        assertEquals(1, factory.engine.conversations[0].cancelCount)
        assertTrue(factory.engine.conversations[0].closed)
        // The next request runs straight away.
        factory.engine.hangUntilCancelled = false
        var response = ""
        manager.generateConversationResponseAsync(
            ConversationState(conversationId = "c2", apiToken = "t", ttlMs = 0),
            listOf(message), {}, { text, _, _ -> response = text }, { org.junit.Assert.fail("unexpected ${it.message}") }
        )
        assertEquals("Hello", response)
    }

    private fun usageManager(counts: Triple<Int, Int, Int> = Triple(7, 3, 10), usageFailure: Throwable? = null): AiEngineManager {
        val manager = newManager(FakeEngineFactory(chunks = listOf("po", "ng"), counts = counts, usageFailure = usageFailure))
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        return manager
    }

    @Test
    fun nonStreamingResponseCarriesTheEngineUsage() = withServer(usageManager(Triple(7, 3, 12))) {
        val text = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(chatBody)
        }.bodyAsText().replace(" ", "").replace("\n", "")
        assertTrue(text, text.contains("\"prompt_tokens\":9"))
        assertTrue(text, text.contains("\"completion_tokens\":3"))
        assertTrue(text, text.contains("\"total_tokens\":12"))
        assertTrue(text, text.contains("\"cached_tokens\":2"))
    }

    @Test
    fun streamWithIncludeUsageEndsWithAUsageChunkThenDone() = withServer(usageManager()) {
        val text = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody("""{"model":"model","stream":true,"stream_options":{"include_usage":true},"messages":[{"role":"user","content":"ping"}]}""")
        }.bodyAsText()
        val events = text.trim().split("\n\n")
        assertEquals("data: [DONE]", events.last())
        assertTrue(text, events[events.size - 2].contains("\"usage\"") && events[events.size - 2].contains("\"choices\":[]"))
        assertTrue(text, events[events.size - 2].contains("\"prompt_tokens\":7"))
    }

    @Test
    fun streamWithoutIncludeUsageHasNoUsageChunk() = withServer(usageManager()) {
        val text = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(streamBody)
        }.bodyAsText()
        assertTrue(text, !text.contains("usage"))
        assertTrue(text, text.trimEnd().endsWith("data: [DONE]"))
    }

    @Test
    fun unreadableUsageGivesTheFixed500() = withServer(usageManager(usageFailure = IllegalStateException("secret detail"))) {
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(chatBody)
        }
        assertEquals(HttpStatusCode.InternalServerError, response.status)
        val text = response.bodyAsText()
        assertError(text, ErrorDetail.USAGE_UNAVAILABLE)
        assertTrue(text, !text.contains("secret detail"))
    }

    @Test
    fun unreadableUsageOnAStreamSendsTheErrorEventWithoutDone() = withServer(usageManager(usageFailure = IllegalStateException("secret detail"))) {
        val text = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(streamBody)
        }.bodyAsText()
        assertError(sseErrorData(text), ErrorDetail.USAGE_UNAVAILABLE)
        assertTrue(text, !text.contains("[DONE]") && !text.contains("secret detail"))
    }

    @Test
    fun aSystemMessageBecomesTheSystemInstructionNotAUserTurn() {
        val factory = FakeEngineFactory(chunks = listOf("ok"))
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        withServer(manager) {
            val response = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody("""{"model":"model","messages":[{"role":"system","content":"Always answer in French."},{"role":"user","content":"hi"}]}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
        }
        assertEquals("Always answer in French.", factory.engine.conversationConfigs.last().systemInstructionText())
    }

    @Test
    fun withoutASystemMessageNoInstructionIsSent() {
        val factory = FakeEngineFactory(chunks = listOf("ok"))
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        withServer(manager) {
            client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody(chatBody)
            }.bodyAsText()
        }
        assertNull(factory.engine.conversationConfigs.last().systemInstructionText())
    }

    @Test
    fun aSystemOnlyRequestIsRejectedWith400AndTheLoadCounterReturnsToZero() = withServer(loadedManager()) {
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody("""{"model":"model","messages":[{"role":"system","content":"Only a system message."}]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertError(response.bodyAsText(), ErrorDetail.NO_USER_MESSAGE)
        awaitLoadZero()
    }

    @Test
    fun anEmptyMessagesArrayIsRejectedWith400OnBothPaths() = withServer(loadedManager()) {
        for (body in listOf("""{"model":"model","messages":[]}""", """{"model":"model","stream":true,"messages":[]}""")) {
            val response = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody(body)
            }
            assertEquals(body, HttpStatusCode.BadRequest, response.status)
        }
        awaitLoadZero()
    }

    @Test
    fun everyInvalidFieldGivesItsFixed400AndTheLoadCounterReturnsToZero() = withServer(loadedManager()) {
        val cases = mapOf(
            """{"model":"model","messages":[{"role":"user","content":"hi"}],"temperature":5}""" to "temperature must be between 0 and 2.0",
            """{"model":"model","messages":[{"role":"user","content":"hi"}],"max_tokens":0}""" to "max_tokens must be at least 1",
            """{"model":"model","messages":[{"role":"user","content":"hi"}],"top_p":0}""" to "top_p must be greater than 0 and at most 1",
            """{"model":"model","messages":[{"role":"user","content":"hi"}],"presence_penalty":3}""" to "presence_penalty must be between -2.0 and 2.0",
            """{"model":"model","stream":true,"messages":[{"role":"user","content":"hi"}],"top_k":0}""" to "top_k must be at least 1"
        )
        for ((body, message) in cases) {
            val response = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody(body)
            }
            assertEquals(body, HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText(), response.bodyAsText().contains(message))
        }
        awaitLoadZero()
    }

    @Test
    fun validLimitsReachTheEngine() {
        val factory = FakeEngineFactory(chunks = listOf("ok"))
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        withServer(manager) {
            val response = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody("""{"model":"model","messages":[{"role":"user","content":"hi"}],"max_tokens":5,"max_completion_tokens":9,"presence_penalty":0.5,"frequency_penalty":-1,"seed":42}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
        }
        val conversation = factory.engine.conversations.last()
        assertEquals(GenerationOptions(maxOutputTokens = 9, presencePenalty = 0.5f, frequencyPenalty = -1f), conversation.lastOptions)
        assertEquals(42, factory.engine.conversationSeeds.last())
    }

    private fun managerWith(factory: FakeEngineFactory): AiEngineManager {
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        return manager
    }

    private suspend fun ApplicationTestBuilder.chat(body: String) = client.post("/v1/chat/completions") {
        header(HttpHeaders.Authorization, "Bearer $validToken")
        header(HttpHeaders.ContentType, "application/json")
        setBody(body)
    }

    private val weather = """{"type":"function","function":{"name":"get_weather","description":"d","parameters":{"type":"object","properties":{"city":{"type":"string"}}}}}"""

    @Test
    fun aToolCallReplyHasFinishReasonToolCallsAndNullContent() {
        val factory = FakeEngineFactory(chunks = emptyList(), toolCalls = listOf(com.google.ai.edge.litertlm.ToolCall("get_weather", mapOf("city" to "Paris"))))
        withServer(managerWith(factory)) {
            val response = chat("""{"model":"model","messages":[{"role":"user","content":"weather in Paris?"}],"tools":[$weather]}""")
            assertEquals(HttpStatusCode.OK, response.status)
            val text = response.bodyAsText().replace(" ", "").replace("\n", "")
            assertTrue(text, text.contains("\"finish_reason\":\"tool_calls\""))
            assertTrue(text, text.contains("\"name\":\"get_weather\""))
            assertTrue(text, text.contains("\"arguments\":\"{\\\"city\\\":\\\"Paris\\\"}\""))
            assertTrue(text, text.contains("\"id\":\"call_"))
            assertFalse(text, text.contains("\"content\""))
            assertFalse(text, text.contains("\"tool_calls\":[{\"index\"")) // a tool call's index is for streaming only
        }
    }

    @Test
    fun aStreamedReplyCarriesReasoningToolCallsAndTheFinishReason() {
        val factory = FakeEngineFactory(
            chunks = emptyList(), thinking = "hmm",
            toolCalls = listOf(com.google.ai.edge.litertlm.ToolCall("get_weather", mapOf("city" to "Paris")))
        )
        withServer(managerWith(factory)) {
            val text = chat("""{"model":"model","stream":true,"reasoning_effort":"high","messages":[{"role":"user","content":"weather?"}],"tools":[$weather]}""").bodyAsText()
            assertTrue(text, text.contains("\"reasoning_content\":\"hmm\""))
            assertTrue(text, text.contains("\"tool_calls\":[{\"index\":0,\"id\":\"call_"))
            assertTrue(text, text.contains("\"finish_reason\":\"tool_calls\""))
            assertTrue(text, text.trimEnd().endsWith("data: [DONE]"))
        }
    }

    @Test
    fun aPlainStreamEndsWithAStopChunkThenDone() = withServer(loadedManager()) {
        val text = chat(streamBody).bodyAsText()
        assertTrue(text, text.contains("\"finish_reason\":\"stop\""))
        assertTrue(text, text.trimEnd().endsWith("data: [DONE]"))
    }

    @Test
    fun reasoningIsReturnedSeparatelyFromTheContent() {
        val factory = FakeEngineFactory(chunks = listOf("answer"), thinking = "thinking text")
        withServer(managerWith(factory)) {
            val text = chat("""{"model":"model","reasoning_effort":"high","messages":[{"role":"user","content":"hi"}]}""").bodyAsText()
            assertTrue(text, text.contains("\"reasoning_content\": \"thinking text\"") || text.contains("\"reasoning_content\":\"thinking text\""))
            assertTrue(text, text.contains("\"content\": \"answer\"") || text.contains("\"content\":\"answer\""))
        }
    }

    @Test
    fun invalidToolRelatedInputGivesFixedMessages400AndTheLoadCounterReturnsToZero() = withServer(loadedManager()) {
        val user = """{"role":"user","content":"hi"}"""
        val cases = mapOf(
            """{"model":"model","messages":[$user],"tools":[$weather],"tool_choice":"required"}""" to "tool_choice must be",
            """{"model":"model","messages":[$user,{"role":"tool","tool_call_id":"nope","content":"x"}]}""" to "unknown tool_call_id",
            """{"model":"model","messages":[$user],"reasoning_effort":"extreme"}""" to "reasoning_effort must be",
            """{"model":"model","messages":[$user],"response_format":{"type":"xml"}}""" to "response_format.type must be",
            """{"model":"model","messages":[$user],"response_format":{"type":"json_schema","json_schema":{"schema":"nope"}}}""" to "must be a JSON object",
            """{"model":"model","messages":[{"role":"assistant","tool_calls":[{"id":"c","function":{"name":"f","arguments":"{broken"}}]},$user]}""" to "JSON object"
        )
        for ((body, message) in cases) {
            val response = chat(body)
            assertEquals(body, HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText(), response.bodyAsText().contains(message))
            assertError(response.bodyAsText(), ErrorDetail.TYPE_INVALID_REQUEST, ErrorDetail.CODE_INVALID_REQUEST, null)
        }
        awaitLoadZero()
    }

    @Test
    fun aValidatorFailureGetsTheInvalidRequestCode() = withServer(loadedManager()) {
        val response = chat("""{"model":"model","n":2,"messages":[{"role":"user","content":"hi"}]}""")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertError(response.bodyAsText(), ErrorDetail.TYPE_INVALID_REQUEST, ErrorDetail.CODE_INVALID_REQUEST, null)
        awaitLoadZero()
    }

    @Test
    fun invalidToolInputOnAStreamAlsoGivesA400AndReleasesTheLoadCounter() = withServer(loadedManager()) {
        val response = chat("""{"model":"model","stream":true,"messages":[{"role":"user","content":"hi"}],"tools":[$weather],"tool_choice":"required"}""")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(response.bodyAsText().contains("tool_choice must be"))
        assertError(response.bodyAsText(), ErrorDetail.TYPE_INVALID_REQUEST, ErrorDetail.CODE_INVALID_REQUEST, null)
        awaitLoadZero()
    }

    @Test
    fun toolsTogetherWithAResponseFormatAreRejected() = withServer(loadedManager()) {
        val response = chat("""{"model":"model","messages":[{"role":"user","content":"hi"}],"tools":[$weather],"response_format":{"type":"json_object"}}""")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(response.bodyAsText().contains("cannot be combined"))
        assertError(response.bodyAsText(), ErrorDetail.TYPE_INVALID_REQUEST, ErrorDetail.CODE_INVALID_REQUEST, null)
    }

    private fun textOnlyManager(): AiEngineManager {
        val manager = newManager(FakeEngineFactory()) { FULL_LLM.copy(supportsVision = false, supportsAudio = false, visionBackends = null, audioBackends = null) }
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        return manager
    }

    // The audio request is an input_audio part: audio_url was removed in 4.0.0
    @Test
    fun imageAndAudioInputToATextOnlyModelGetFixed400sAndTheLoadCounterReturnsToZero() = withServer(textOnlyManager()) {
        val image = """{"model":"model","messages":[{"role":"user","content":[{"type":"text","text":"x"},{"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}}]}]}"""
        val audio = """{"model":"model","stream":true,"messages":[{"role":"user","content":[{"type":"input_audio","input_audio":{"data":"AAAA","format":"wav"}}]}]}"""
        for ((body, detail) in listOf(image to ErrorDetail.IMAGE_UNSUPPORTED, audio to ErrorDetail.AUDIO_UNSUPPORTED)) {
            val response = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody(body)
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), detail)
        }
        awaitLoadZero()
        // Plain text still works on a text-only model
        val ok = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(chatBody)
        }
        assertEquals(HttpStatusCode.OK, ok.status)
    }

    @Test
    fun anAudioUrlPartIs400AndAnInputAudioPartIsServed() = withServer(loadedManager()) {
        // 4.0.0 break: audio_url is removed; input_audio is OpenAI's part
        val audioUrl = """{"model":"model","messages":[{"role":"user","content":[{"type":"audio_url","audio_url":{"url":"data:audio/wav;base64,AAAA"}}]}]}"""
        val removed = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(audioUrl)
        }
        assertEquals(HttpStatusCode.BadRequest, removed.status)
        assertError(removed.bodyAsText(), ErrorDetail.invalidRequest(ChatRequestValidator.MESSAGE_AUDIO_URL_REMOVED))
        val inputAudio = """{"model":"model","messages":[{"role":"user","content":[{"type":"text","text":"x"},{"type":"input_audio","input_audio":{"data":"AAAA","format":"wav"}}]}]}"""
        val served = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(inputAudio)
        }
        assertEquals(HttpStatusCode.OK, served.status)
    }

    @Test
    fun finishReasonIsLengthWhenTheOutputCapIsReachedOnBothPaths() = withServer(usageManager()) {
        // the fake engine reports 3 decoded tokens
        for (stream in listOf(false, true)) {
            val text = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody("""{"model":"model","stream":$stream,"max_tokens":3,"messages":[{"role":"user","content":"ping"}]}""")
            }.bodyAsText().replace(" ", "").replace("\n", "")
            assertTrue(text, text.contains("\"finish_reason\":\"length\""))
        }
        val uncapped = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(chatBody)
        }.bodyAsText().replace(" ", "").replace("\n", "")
        assertTrue(uncapped, uncapped.contains("\"finish_reason\":\"stop\""))
    }

    @Test
    fun moreThanOneChoiceIsA400AndTheLoadCounterReturnsToZero() = withServer(loadedManager()) {
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody("""{"model":"model","n":2,"messages":[{"role":"user","content":"hi"}]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(response.bodyAsText().contains("n must be 1"))
        assertError(response.bodyAsText(), ErrorDetail.TYPE_INVALID_REQUEST, ErrorDetail.CODE_INVALID_REQUEST, null)
        awaitLoadZero()
    }

    @Test
    fun anyUnreadableBodyGivesTheFixed400AndTheLoadCounterReturnsToZero() = withServer(loadedManager()) {
        val user = """{"role":"user","content":"hi"}"""
        val bodies = listOf(
            "not json", "{", "", """{"model":"model","seed":1.5,"messages":[$user]}""", """{"model":"model","max_tokens":"abc","messages":[$user]}""",
            """{"model":"model","max_tokens":99999999999,"messages":[$user]}""", """{"model":"model","stream":true}""", """{}""", """{"model":"model","messages":[null]}""",
            """{"model":"model","stream":true,"messages":[null]}""", """{"model":"model","messages":[{"content":"no role"}]}""", """{"model":"model","stream":true,"messages":"nope"}"""
        )
        for (body in bodies) {
            val response = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody(body)
            }
            assertEquals(body, HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), ErrorDetail.INVALID_REQUEST_BODY)
        }
        val plain = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "text/plain")
            setBody("""{"model":"model","messages":[$user]}""")
        }
        assertEquals(HttpStatusCode.BadRequest, plain.status)
        assertError(plain.bodyAsText(), ErrorDetail.INVALID_REQUEST_BODY)
        awaitLoadZero()
    }

    @Test
    fun anAssistantTurnWithToolCallsAndNoContentIsStillAccepted() = withServer(loadedManager()) {
        val body = """{"model":"model","messages":[{"role":"user","content":"weather?"},{"role":"assistant","tool_calls":[{"id":"call_1","function":{"name":"f","arguments":"{}"}}]},{"role":"tool","tool_call_id":"call_1","content":"sunny"}]}"""
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody(body)
        }
        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun aNonStreamingClientThatDisconnectsCancelsTheGenerationAndFreesTheLock() {
        val factory = FakeEngineFactory(hangUntilCancelled = true)
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        val fired = java.util.concurrent.atomic.AtomicInteger()
        val disposed = java.util.concurrent.atomic.AtomicInteger()
        val gone: (io.ktor.server.application.ApplicationCall, () -> Unit) -> kotlinx.coroutines.DisposableHandle? = { _, onGone ->
            // only the first request's client goes away
            if (fired.get() == 0) Thread {
                val deadline = System.currentTimeMillis() + 5_000
                while (factory.engine.conversations.firstOrNull()?.sent != 1 && System.currentTimeMillis() < deadline) Thread.sleep(5)
                fired.incrementAndGet()
                onGone()
            }.start() else Unit
            kotlinx.coroutines.DisposableHandle { disposed.incrementAndGet() }
        }
        val server = OpenAIServer(manager, gone) { it == validToken }
        testApplication {
            application { with(server) { module() } }
            val response = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody(chatBody)
            }
            // The handler sent no response of its own: no body
            assertEquals("", response.bodyAsText())
            assertEquals(1, fired.get())
            assertEquals(1, factory.engine.conversations[0].cancelCount)
            assertTrue(factory.engine.conversations[0].closed)
            assertEquals(1, disposed.get())
            awaitLoadZero()
            // The lock is free: the next request completes
            factory.engine.hangUntilCancelled = false
            val ok = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody(chatBody)
            }
            assertEquals(HttpStatusCode.OK, ok.status)
        }
    }

    /** A seam that records disposes and lets the test decide when the client goes away. */
    private class GoneSeam(private val fire: (onGone: () -> Unit) -> Unit) {
        val disposed = java.util.concurrent.atomic.AtomicInteger()
        val watched = java.util.concurrent.atomic.AtomicInteger()
        val watch: (io.ktor.server.application.ApplicationCall, () -> Unit) -> kotlinx.coroutines.DisposableHandle? = { _, onGone ->
            watched.incrementAndGet()
            fire(onGone)
            kotlinx.coroutines.DisposableHandle { disposed.incrementAndGet() }
        }
    }

    private fun withGoneSeam(manager: AiEngineManager, seam: GoneSeam, block: suspend ApplicationTestBuilder.() -> Unit) {
        // A long generation timeout: a hanging generation that ends without "Generation timed out" was ended by the disconnect
        val server = OpenAIServer(manager, seam.watch) { it == validToken }.also { it.generationTimeoutMs = 30_000 }
        testApplication {
            application { with(server) { module() } }
            block()
        }
    }

    /**
     * Fires the client-gone callback once the prompt was sent to the engine (prefill, no token yet), whichever of the
     * send and the watcher's registration comes first. No polling: the fake engine reports the send.
     */
    private class GoneAfterPrompt {
        private var onGone: (() -> Unit)? = null
        private var promptSent = false
        val fireCount = java.util.concurrent.atomic.AtomicInteger()

        /** Only the first request's watcher is kept. */
        @Synchronized fun watched(callback: () -> Unit) { if (onGone == null) onGone = callback; fireIfReady() }
        @Synchronized fun promptSent() { promptSent = true; fireIfReady() }
        private fun fireIfReady() {
            val callback = onGone ?: return
            if (promptSent && fireCount.get() == 0) { fireCount.incrementAndGet(); callback() }
        }
    }

    @Test
    fun aStreamingClientThatLeavesDuringPrefillCancelsTheGenerationAndFreesTheLock() {
        val (manager, factory) = hangingManager()
        val gone = GoneAfterPrompt()
        factory.engine.onSendMessage = { gone.promptSent() }
        val seam = GoneSeam { onGone -> gone.watched(onGone) }
        withGoneSeam(manager, seam) {
            // Without the watcher only the 30 s generation timeout would end this request, with "Generation timed out"
            val text = post(streamBody).bodyAsText()
            assertEquals(1, gone.fireCount.get())
            assertFalse(text, text.contains("Generation timed out"))
            assertFalse(text, text.contains("[DONE]"))
            assertTrue(factory.engine.conversations[0].cancelCount >= 1)
            assertTrue(factory.engine.conversations[0].closed)
            assertEquals(1, seam.disposed.get())
            awaitLoadZero()
            factory.engine.onSendMessage = null
            factory.engine.hangUntilCancelled = false
            assertEquals(HttpStatusCode.OK, post(streamBody).status)
        }
    }

    @Test
    fun aStreamingClientWhoseConnectionIsAlreadyClosedWhenWatchedIsCancelled() {
        val (manager, factory) = hangingManager()
        val first = java.util.concurrent.atomic.AtomicBoolean(true)
        // the connection is already closed when the watcher is registered (the generation may not have started yet)
        val seam = GoneSeam { onGone -> if (first.getAndSet(false)) onGone() }
        withGoneSeam(manager, seam) {
            // Without the watcher only the 30 s generation timeout would end this request, with "Generation timed out"
            val text = post(streamBody).bodyAsText()
            assertFalse(text, text.contains("Generation timed out"))
            assertEquals(1, seam.disposed.get())
            awaitLoadZero()
            // a conversation exists only if the generation got that far (at most one); then it was cancelled and closed
            assertTrue(factory.engine.conversations.size <= 1)
            for (conversation in factory.engine.conversations) {
                assertTrue(conversation.cancelCount >= 1)
                assertTrue(conversation.closed)
            }
            factory.engine.hangUntilCancelled = false
            assertEquals(HttpStatusCode.OK, post(streamBody).status)
        }
    }

    @Test
    fun aCloseAfterAFinishedStreamChangesNothing() {
        val factory = FakeEngineFactory(chunks = listOf("po", "ng"))
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        var gone: (() -> Unit)? = null
        val seam = GoneSeam { onGone -> gone = onGone }
        withGoneSeam(manager, seam) {
            val text = post(streamBody).bodyAsText()
            assertTrue(text, text.trimEnd().endsWith("data: [DONE]"))
            // the connection closes after the reply was sent
            requireNotNull(gone).invoke()
            assertEquals(1, seam.watched.get())
            assertEquals(0, factory.engine.conversations[0].cancelCount)
            // not closed: the finished conversation went into the cache
            assertFalse(factory.engine.conversations[0].closed)
            awaitLoadZero()
        }
    }

    @Test
    fun stopForGoneClientCancelsOnlyWhenItEndsTheStream() {
        val open = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val job = kotlinx.coroutines.Job()
        assertTrue(OpenAIServer.stopForGoneClient(open, job))
        assertTrue(open.isClosedForSend)
        assertTrue(job.isCancelled)

        // the reply's end (or an error) already closed the channel: the job is left alone
        val finished = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        finished.close()
        val running = kotlinx.coroutines.Job()
        assertFalse(OpenAIServer.stopForGoneClient(finished, running))
        assertFalse(running.isCancelled)
    }

    @Test
    fun everyExitOfTheChatHandlerLeavesTheLoadCounterAtZero() {
        // engine error (500 non-streaming, SSE error event streaming)
        val failing = newManager(FakeEngineFactory(failure = IllegalStateException("boom")))
        runBlocking { failing.loadModel(modelFile(), "CPU") }
        withServer(failing) {
            for (body in listOf(chatBody, streamBody)) {
                client.post("/v1/chat/completions") {
                    header(HttpHeaders.Authorization, "Bearer $validToken")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody(body)
                }.bodyAsText()
            }
            awaitLoadZero()
        }
        // model not loaded (/v1/load answers 503 then, so the counter is checked by the next request below)
        withRoutedServer(routedServer(listOf(entry("model", state = EntryState.UNLOADED)))) {
            for (body in listOf(chatBody, streamBody)) {
                val response = client.post("/v1/chat/completions") {
                    header(HttpHeaders.Authorization, "Bearer $validToken")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody(body)
                }
                // 4.0.0 break: a model that is not loaded is a real 503 (it was a 400, or an error event on a 200 when streaming)
                assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
                assertTrue(response.bodyAsText(), response.bodyAsText().contains("Model not loaded"))
            }
        }
        // success on both paths
        withServer(loadedManager()) {
            for (body in listOf(chatBody, streamBody)) {
                client.post("/v1/chat/completions") {
                    header(HttpHeaders.Authorization, "Bearer $validToken")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody(body)
                }.bodyAsText()
            }
            awaitLoadZero()
        }
    }

    @Test
    fun clientErrorGivesCatalogueEntriesOnly() {
        val fallback = ErrorDetail.BAD_REQUEST
        assertEquals(ErrorDetail.SERVER_BUSY, OpenAIServer.clientError(EngineBusyException(), fallback))
        assertEquals(ErrorDetail.GENERATION_TIMEOUT, OpenAIServer.clientError(GenerationTimeoutException(), fallback))
        assertEquals(ErrorDetail.USAGE_UNAVAILABLE, OpenAIServer.clientError(UsageUnavailableException(IllegalStateException("x")), fallback))
        assertEquals(ErrorDetail.MODEL_NOT_LOADED, OpenAIServer.clientError(ModelNotLoadedException(), fallback))
        assertEquals(fallback, OpenAIServer.clientError(IllegalStateException("secret detail"), fallback))
        assertEquals(fallback, OpenAIServer.clientError(IllegalStateException("Model not loaded"), fallback))
    }

    @Test
    fun anEngineFailureNeverEchoesTheExceptionText() {
        val failing = newManager(FakeEngineFactory(failure = IllegalStateException("boom")))
        runBlocking { failing.loadModel(modelFile(), "CPU") }
        withServer(failing) {
            val plain = post(chatBody)
            assertEquals(HttpStatusCode.InternalServerError, plain.status)
            assertError(plain.bodyAsText(), ErrorDetail.INFERENCE_FAILED)
            val streamText = post(streamBody).bodyAsText()
            assertError(sseErrorData(streamText), ErrorDetail.INFERENCE_FAILED)
            assertFalse(streamText, streamText.contains("boom"))
            assertFalse(streamText, streamText.contains("[DONE]"))
            awaitLoadZero()
        }
    }

    @Test
    fun aRequestForAModelThatIsNotLoadedGetsTheFixedMessage() =
        withRoutedServer(routedServer(listOf(entry("model", state = EntryState.UNLOADED)))) {
            // 4.0.0 break: chat for a model that is not loaded was 400 and is 503
            val response = post(chatBody)
            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertError(response.bodyAsText(), "server_error", "model_not_loaded", "Model not loaded", param = "model")
        }

    @Test
    fun anUnexpectedFailureInTheChatHandlerGetsTheFixedBadRequest() {
        // Any exception the chat handler does not expect reaches the outer catch; here the disconnect watcher throws
        // (the generation has just been launched and is cancelled with it).
        val failingWatch: (io.ktor.server.application.ApplicationCall, () -> Unit) -> kotlinx.coroutines.DisposableHandle? =
            { _, _ -> throw IllegalStateException("secret detail /data/x") }
        val server = OpenAIServer(loadedManager(), failingWatch) { it == validToken }
        testApplication {
            application { with(server) { module() } }
            val response = post(chatBody)
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), ErrorDetail.BAD_REQUEST)
            assertFalse(response.bodyAsText().contains("secret"))
            awaitLoadZero()
        }
    }

    @Test
    fun aStopSequenceEndsTheOutputOnBothPathsWithFinishReasonStop() {
        val factory = FakeEngineFactory(chunks = listOf("one ", "two ", "three"))
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        withServer(manager) {
            for (stream in listOf(false, true)) {
                val text = client.post("/v1/chat/completions") {
                    header(HttpHeaders.Authorization, "Bearer $validToken")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody("""{"model":"model","stream":$stream,"stop":["two"],"messages":[{"role":"user","content":"count"}]}""")
                }.bodyAsText()
                assertTrue(text, !text.contains("two") && !text.contains("three"))
                assertTrue(text, text.contains("one"))
                assertTrue(text, text.replace(" ", "").contains("\"finish_reason\":\"stop\""))
                if (stream) assertTrue(text, text.trimEnd().endsWith("data: [DONE]"))
            }
            awaitLoadZero()
            val bad = client.post("/v1/chat/completions") {
                header(HttpHeaders.Authorization, "Bearer $validToken")
                header(HttpHeaders.ContentType, "application/json")
                setBody("""{"model":"model","stop":5,"messages":[{"role":"user","content":"count"}]}""")
            }
            assertEquals(HttpStatusCode.BadRequest, bad.status)
            awaitLoadZero()
        }
    }

    /** The one `data:` line of an SSE body that holds an error; every data line must parse as JSON on its own. */
    private fun sseErrorData(text: String): String {
        val lines = text.lines().filter { it.startsWith("data: ") && !it.contains("[DONE]") }.map { it.removePrefix("data: ") }
        lines.forEach { com.google.gson.JsonParser.parseString(it) }
        return lines.single { com.google.gson.JsonParser.parseString(it).asJsonObject.has("error") }
    }

    private fun hangingManager(): Pair<AiEngineManager, FakeEngineFactory> {
        val factory = FakeEngineFactory(hangUntilCancelled = true)
        val manager = newManager(factory)
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        return manager to factory
    }

    private suspend fun ApplicationTestBuilder.post(body: String) = client.post("/v1/chat/completions") {
        header(HttpHeaders.Authorization, "Bearer $validToken")
        header(HttpHeaders.ContentType, "application/json")
        setBody(body)
    }

    @Test
    fun requestsBeyondTheCapGetAnImmediate503WithRetryAfterAndHeldOnesTimeOutWith504() {
        val (manager, _) = hangingManager()
        withServer(manager, { maxActiveRequests = 2; queueWaitMs = 10_000; generationTimeoutMs = 1_000 }) {
            kotlinx.coroutines.coroutineScope {
                val a = this@coroutineScope.async { post(chatBody) }
                val b = this@coroutineScope.async { post(chatBody) }
                var load = ""
                var tries = 0
                while (!load.contains("\"load\":2") && tries++ < 200) {
                    kotlinx.coroutines.delay(25)
                    load = client.get("/v1/load") { header(HttpHeaders.Authorization, "Bearer $validToken") }.bodyAsText().replace(" ", "")
                }
                assertTrue(load, load.contains("\"load\":2"))
                val refused = post(chatBody)
                assertEquals(HttpStatusCode.ServiceUnavailable, refused.status)
                assertEquals("5", refused.headers[HttpHeaders.RetryAfter])
                assertError(refused.bodyAsText(), ErrorDetail.SERVER_BUSY)
                val first = a.await()
                assertEquals(HttpStatusCode.GatewayTimeout, first.status)
                assertError(first.bodyAsText(), ErrorDetail.GENERATION_TIMEOUT)
                val last = b.await()
                assertEquals(HttpStatusCode.GatewayTimeout, last.status)
                assertError(last.bodyAsText(), ErrorDetail.GENERATION_TIMEOUT)
            }
            awaitLoadZero()
        }
    }

    @Test
    fun aRequestThatWaitsTooLongForTheEngineGets503AndAHungStreamGetsAnErrorEventWithoutDone() {
        val (manager, factory) = hangingManager()
        withServer(manager, { queueWaitMs = 300; generationTimeoutMs = 1_500 }) {
            kotlinx.coroutines.coroutineScope {
                val first = this@coroutineScope.async { post(streamBody).bodyAsText() }
                kotlinx.coroutines.withTimeout(5_000) { while (factory.engine.conversations.firstOrNull()?.sent != 1) kotlinx.coroutines.delay(10) }
                val queued = post(chatBody)
                assertEquals(HttpStatusCode.ServiceUnavailable, queued.status)
                assertEquals("5", queued.headers[HttpHeaders.RetryAfter])
                assertError(queued.bodyAsText(), ErrorDetail.SERVER_BUSY)
                val text = first.await()
                assertError(sseErrorData(text), ErrorDetail.GENERATION_TIMEOUT)
                assertTrue(text, !text.contains("[DONE]"))
            }
            awaitLoadZero()
        }
    }

    @Test
    fun aStreamThatWaitsTooLongForTheEngineGetsAServerBusyErrorEvent() {
        val (manager, factory) = hangingManager()
        withServer(manager, { queueWaitMs = 300; generationTimeoutMs = 1_500 }) {
            kotlinx.coroutines.coroutineScope {
                val first = this@coroutineScope.async { post(streamBody).bodyAsText() }
                kotlinx.coroutines.withTimeout(5_000) { while (factory.engine.conversations.firstOrNull()?.sent != 1) kotlinx.coroutines.delay(10) }
                val queued = post(streamBody).bodyAsText()
                assertError(sseErrorData(queued), ErrorDetail.SERVER_BUSY)
                assertFalse(queued, queued.contains("[DONE]"))
                first.await()
            }
            awaitLoadZero()
        }
    }

    private fun modelsManager(
        capabilities: ModelCapabilities = FULL_LLM,
        maxNumTokens: Int? = null
    ): AiEngineManager {
        val manager = newManager(FakeEngineFactory()) { capabilities }
        runBlocking { manager.loadModel(modelFile(), "CPU", maxNumTokens = maxNumTokens) }
        return manager
    }

    private suspend fun ApplicationTestBuilder.models(): com.google.gson.JsonObject {
        val response = client.get("/v1/models") { header(HttpHeaders.Authorization, "Bearer $validToken") }
        assertEquals(HttpStatusCode.OK, response.status)
        return com.google.gson.JsonParser.parseString(response.bodyAsText()).asJsonObject
    }

    private suspend fun ApplicationTestBuilder.onlyModel(): com.google.gson.JsonObject {
        val root = models()
        assertEquals("list", root["object"].asString)
        assertEquals(1, root["data"].asJsonArray.size())
        return root["data"].asJsonArray[0].asJsonObject
    }

    @Test
    fun modelsReportsTheLoadedModel() = withServer(modelsManager(FULL_LLM.copy(maxContextTokens = 8192, supportsThinking = false))) {
        val model = onlyModel()
        assertEquals("model", model["id"].asString)
        assertEquals("model", model["object"].asString)
        assertEquals("user", model["owned_by"].asString)
        assertEquals(8192, model["context_length"].asInt)
        assertEquals(8192, model["max_context_length"].asInt)
        assertFalse(model["dynamic_context"].asBoolean)
        val flags = model["capabilities"].asJsonObject
        assertTrue(flags["vision"].asBoolean)
        assertTrue(flags["audio"].asBoolean)
        assertTrue(flags["tools"].asBoolean)
        assertFalse(flags["thinking"].asBoolean)
    }

    @Test
    fun modelsWithNoModelLoadedIsAnEmptyList() = withServer(newManager(FakeEngineFactory())) {
        val response = client.get("/v1/models") { header(HttpHeaders.Authorization, "Bearer $validToken") }
        assertEquals(HttpStatusCode.OK, response.status)
        val root = com.google.gson.JsonParser.parseString(response.bodyAsText()).asJsonObject
        assertEquals("list", root["object"].asString)
        assertEquals(0, root["data"].asJsonArray.size())
    }

    @Test
    fun modelsAfterTheModelIsClosedIsAnEmptyList() {
        val manager = modelsManager()
        manager.close()
        withServer(manager) { assertEquals(0, models()["data"].asJsonArray.size()) }
    }

    @Test
    fun modelsReportsTheClampedContext() = withServer(modelsManager(FULL_LLM.copy(maxContextTokens = 4096), maxNumTokens = 10_000)) {
        val model = onlyModel()
        assertEquals(4096, model["context_length"].asInt)
        assertEquals(4096, model["max_context_length"].asInt)
        assertFalse(model["dynamic_context"].asBoolean)
    }

    @Test
    fun modelsReportsADynamicContextAboveTheDeclaredMaximum() =
        withServer(modelsManager(FULL_LLM.copy(maxContextTokens = 4096, dynamicContext = true), maxNumTokens = 10_000)) {
            val model = onlyModel()
            assertEquals(10_000, model["context_length"].asInt)
            assertEquals(4096, model["max_context_length"].asInt)
            assertTrue(model["dynamic_context"].asBoolean)
        }

    @Test
    fun modelsOmitsAnUndeclaredMaximumAndAnUnknownContext() = withServer(modelsManager(FULL_LLM)) {
        val model = onlyModel()
        assertFalse(model.has("max_context_length"))
        assertFalse(model.has("context_length"))
    }

    @Test
    fun modelsWithARequestedSizeButNoDeclaredMaximumReportsOnlyTheContext() = withServer(modelsManager(FULL_LLM, maxNumTokens = 6000)) {
        val model = onlyModel()
        assertEquals(6000, model["context_length"].asInt)
        assertFalse(model.has("max_context_length"))
    }

    @Test
    fun modelsReportsATextOnlyModelWithoutEncoders() = withServer(textOnlyManager()) {
        val flags = onlyModel()["capabilities"].asJsonObject
        assertFalse(flags["vision"].asBoolean)
        assertFalse(flags["audio"].asBoolean)
    }

    @Test
    fun modelsReportsWhatARequestIsAcceptedForNotTheMetadata() =
        withServer(modelsManager(FULL_LLM.copy(visionBackends = null, audioBackends = null))) {
            // The metadata says vision and audio, but no encoder can run: an image request would be a 400.
            val flags = onlyModel()["capabilities"].asJsonObject
            assertFalse(flags["vision"].asBoolean)
            assertFalse(flags["audio"].asBoolean)
        }

    @Test
    fun modelsCreatedIsTheLoadTimeAndStaysTheSame() {
        var now = 1_000L
        val manager = newManager(FakeEngineFactory()).also { it.clock = { now } }
        runBlocking { manager.loadModel(modelFile(), "CPU") }
        val loadedAt = requireNotNull(manager.loadedModel).createdSeconds
        assertEquals(1_000L, loadedAt)
        now = 5_000L // a per-call clock would now differ
        withServer(manager) {
            assertEquals(loadedAt, onlyModel()["created"].asLong)
            assertEquals(loadedAt, onlyModel()["created"].asLong)
        }
    }

    @Test
    fun aChatRequestNamingAnotherModelIsNotFound() = withServer(modelsManager()) {
        // 4.0.0 break: a made-up model used to be answered by the loaded model
        val response = client.post("/v1/chat/completions") {
            header(HttpHeaders.Authorization, "Bearer $validToken")
            header(HttpHeaders.ContentType, "application/json")
            setBody("""{"model":"something-else","messages":[{"role":"user","content":"ping"}]}""")
        }
        assertEquals(HttpStatusCode.NotFound, response.status)
        assertError(response.bodyAsText(), "invalid_request_error", "model_not_found", "The model 'something-else' does not exist", param = "model")
    }

    // --- routing by model (AEAC-54) ---

    private fun bodyFor(model: String?, stream: Boolean) =
        "{" + (model?.let { "\"model\":\"$it\"," } ?: "") + "\"stream\":$stream,\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]}"

    @Test
    fun theResponseNamesTheModelThatServedIt() = withServer(loadedManager()) {
        val plain = post(bodyFor("model", false)).bodyAsText()
        assertEquals("model", com.google.gson.JsonParser.parseString(plain).asJsonObject["model"].asString)
        val stream = post(bodyFor("model", true)).bodyAsText()
        assertTrue(stream, stream.contains("\"model\": \"model\"") || stream.contains("\"model\":\"model\""))
    }

    @Test
    fun aMissingOrEmptyModelIs400WithParamModelStreamingOrNot() = withServer(loadedManager()) {
        for (stream in listOf(false, true)) {
            for (model in listOf(null, "")) {
                val response = post(bodyFor(model, stream))
                assertEquals("$model $stream", HttpStatusCode.BadRequest, response.status)
                assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", "model is required", param = "model")
            }
        }
    }

    @Test
    fun anUnknownModelIs404BeforeAnyStreamLine() = withServer(loadedManager()) {
        for (stream in listOf(false, true)) {
            val response = post(bodyFor("nope", stream))
            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals(null, response.headers[HttpHeaders.RetryAfter])
            val text = response.bodyAsText()
            assertFalse(text, text.contains("data:"))
            assertError(text, "invalid_request_error", "model_not_found", "The model 'nope' does not exist", param = "model")
        }
    }

    @Test
    fun aModelThatIsLoadingIs503WithRetryAfter() = withRoutedServer(routedServer(listOf(entry("m", state = EntryState.LOADING)))) {
        for (stream in listOf(false, true)) {
            val response = post(bodyFor("m", stream))
            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertEquals("5", response.headers[HttpHeaders.RetryAfter])
            val text = response.bodyAsText()
            assertFalse(text, text.contains("data:"))
            assertError(text, "server_error", "model_not_loaded", "Model not loaded", param = "model")
        }
    }

    @Test
    fun anUnloadedOrFailedModelIs503WithoutRetryAfter() {
        for (state in listOf(EntryState.UNLOADED, EntryState.FAILED)) {
            withRoutedServer(routedServer(listOf(entry("m", state = state)))) {
                for (stream in listOf(false, true)) {
                    val response = post(bodyFor("m", stream))
                    assertEquals("$state", HttpStatusCode.ServiceUnavailable, response.status)
                    assertEquals("$state", null, response.headers[HttpHeaders.RetryAfter])
                    val text = response.bodyAsText()
                    assertFalse(text, text.contains("data:"))
                    assertError(text, "server_error", "model_not_loaded", "Model not loaded", param = "model")
                }
            }
        }
    }

    @Test
    fun anEmbeddingModelOnChatIs400WithParamModel() = withRoutedServer(routedServer(listOf(entry("embed", EntryKind.EMBEDDING)))) {
        for (stream in listOf(false, true)) {
            val response = post(bodyFor("embed", stream))
            assertEquals(HttpStatusCode.BadRequest, response.status)
            val text = response.bodyAsText()
            assertFalse(text, text.contains("data:"))
            assertError(text, "invalid_request_error", "invalid_request", "The model 'embed' does not support this endpoint", param = "model")
        }
    }

    @Test
    fun aModelUnloadedBetweenTheRouteAndTheEngineIs503() {
        // the router still says READY, the engine holds nothing: the engine's ModelNotLoadedException becomes a 503
        val empty = AiEngineManager(FakeEngineFactory())
        withRoutedServer(routedServer(listOf(entry("m")), mapOf("m" to empty))) {
            val response = post(bodyFor("m", false))
            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertError(response.bodyAsText(), "server_error", "model_not_loaded", "Model not loaded", param = "model")
        }
    }

    @Test
    fun twoChatModelsAreEachAnsweredByTheirOwnEngine() {
        val first = newManager(FakeEngineFactory(chunks = listOf("one")))
        val second = newManager(FakeEngineFactory(chunks = listOf("two")))
        runBlocking {
            first.loadModel(java.io.File(tmp.newFolder(), "alpha.litertlm").also { it.createNewFile() }.absolutePath, "CPU")
            second.loadModel(java.io.File(tmp.newFolder(), "beta.litertlm").also { it.createNewFile() }.absolutePath, "CPU")
        }
        val server = routedServer(listOf(entry("alpha"), entry("beta")), mapOf("alpha" to first, "beta" to second))
        withRoutedServer(server) {
            val a = post(bodyFor("alpha", false)).bodyAsText()
            val b = post(bodyFor("beta", false)).bodyAsText()
            assertTrue(a, a.contains("one") && !a.contains("two"))
            assertTrue(b, b.contains("two") && !b.contains("one"))
            assertEquals("alpha", com.google.gson.JsonParser.parseString(a).asJsonObject["model"].asString)
            assertEquals("beta", com.google.gson.JsonParser.parseString(b).asJsonObject["model"].asString)
            val streamed = post(bodyFor("beta", true)).bodyAsText()
            assertTrue(streamed, streamed.contains("two") && !streamed.contains("one"))
        }
    }

    // ----- Model routes and unknown URLs (AEAC-57)

    private val auth = { builder: io.ktor.client.request.HttpRequestBuilder -> builder.header(HttpHeaders.Authorization, "Bearer $validToken") }

    private fun chatInfo(id: String, vision: Boolean = false) =
        ModelInfo.from(LoadedModel(id, 5L, 4096, FULL_LLM, vision = vision, audio = false), "CPU")

    private fun embedInfo(id: String, dimension: Int = 768) = ModelInfo.fromEmbedding(id, 6L, "GPU", InputModes(), dimension)

    private fun withModels(models: List<ModelInfo>, block: suspend ApplicationTestBuilder.() -> Unit) {
        val server = OpenAIServer(chatSource = { newManager(FakeEngineFactory()) }, modelsSource = { models }) { it == validToken }
        testApplication {
            application { with(server) { module() } }
            block()
        }
    }

    @Test
    fun theListHasEveryReadyModelChatFirstThenEmbeddingEachById() =
        withModels(listOf(embedInfo("zeta-embed"), chatInfo("beta"), embedInfo("alpha-embed", 384), chatInfo("alpha", vision = true))) {
            val data = models()["data"].asJsonArray.map { it.asJsonObject }
            assertEquals(listOf("alpha", "beta", "alpha-embed", "zeta-embed"), data.map { it["id"].asString })
            assertEquals(listOf("chat", "chat", "embedding", "embedding"), data.map { it["kind"].asString })
            assertEquals(listOf("text", "image"), data[0]["input_modalities"].asJsonArray.map { it.asString })
            assertEquals(4096, data[0]["context_length"].asInt)
            assertEquals("CPU", data[0]["backend"].asString)
            assertEquals(384, data[2]["dimensions"].asInt)
            assertEquals(listOf(384, 256, 128), data[2]["supported_dimensions"].asJsonArray.map { it.asInt })
            assertEquals("GPU", data[2]["backend"].asString)
            assertFalse(data[2].has("capabilities"))
            assertFalse(data[2].has("context_length"))
        }

    @Test
    fun retrievingAModelGivesItsListEntry() = withModels(listOf(chatInfo("alpha"), embedInfo("embed"))) {
        val chat = client.get("/v1/models/alpha", auth)
        assertEquals(HttpStatusCode.OK, chat.status)
        val chatJson = com.google.gson.JsonParser.parseString(chat.bodyAsText()).asJsonObject
        assertEquals("alpha", chatJson["id"].asString)
        assertEquals("chat", chatJson["kind"].asString)
        assertTrue(chatJson["capabilities"].isJsonObject)
        val embedding = com.google.gson.JsonParser.parseString(client.get("/v1/models/embed", auth).bodyAsText()).asJsonObject
        assertEquals("embedding", embedding["kind"].asString)
        assertEquals(768, embedding["dimensions"].asInt)
        // The retrieved entry is the one the list holds for that id.
        assertEquals(models()["data"].asJsonArray[1], embedding)
    }

    @Test
    fun retrievingAnUnknownOrUnlistedModelIs404ModelNotFound() = withModels(listOf(chatInfo("alpha"))) {
        val response = client.get("/v1/models/loading-one", auth)
        assertEquals(HttpStatusCode.NotFound, response.status)
        val text = response.bodyAsText()
        val error = com.google.gson.JsonParser.parseString(text).asJsonObject["error"].asJsonObject
        assertEquals(listOf("message", "type", "code", "param"), error.keySet().toList())
        assertEquals("The model 'loading-one' does not exist", error["message"].asString)
        assertEquals("invalid_request_error", error["type"].asString)
        assertEquals("model_not_found", error["code"].asString)
        assertEquals("model", error["param"].asString)
    }

    @Test
    fun theModelRoutesNeedAToken() = withModels(listOf(chatInfo("alpha"))) {
        for (path in listOf("/v1/models", "/v1/models/alpha", "/v1/models/missing")) {
            val response = client.get(path)
            assertEquals(path, HttpStatusCode.Unauthorized, response.status)
            assertError(response.bodyAsText(), ErrorDetail.INVALID_API_KEY)
        }
    }

    @Test
    fun theListWithNothingReadyIsEmpty() = withModels(emptyList()) {
        assertEquals(0, models()["data"].asJsonArray.size())
    }

    @Test
    fun anUnknownPathIs404UnknownUrlInOpenAIsShape() = withServer(newManager(FakeEngineFactory())) {
        for (path in listOf("/v1/nope", "/v1/embeddings/x/y", "/elsewhere", "/")) {
            val response = client.get(path, auth)
            assertEquals(path, HttpStatusCode.NotFound, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "unknown_url", "Unknown request URL: GET $path")
        }
    }

    @Test
    fun aWrongMethodOnAKnownRouteIs404UnknownUrl() = withServer(newManager(FakeEngineFactory())) {
        val post = client.post("/v1/models", auth)
        assertEquals(HttpStatusCode.NotFound, post.status)
        assertError(post.bodyAsText(), "invalid_request_error", "unknown_url", "Unknown request URL: POST /v1/models")
        val get = client.get("/v1/chat/completions", auth)
        assertEquals(HttpStatusCode.NotFound, get.status)
        assertError(get.bodyAsText(), "invalid_request_error", "unknown_url", "Unknown request URL: GET /v1/chat/completions")
        val health = client.post("/health", auth)
        assertEquals(HttpStatusCode.NotFound, health.status)
        assertError(health.bodyAsText(), "invalid_request_error", "unknown_url", "Unknown request URL: POST /health")
        val retrieve = client.post("/v1/models/x", auth)
        assertEquals(HttpStatusCode.NotFound, retrieve.status)
        assertError(retrieve.bodyAsText(), "invalid_request_error", "unknown_url", "Unknown request URL: POST /v1/models/x")
    }

    @Test
    fun underV1TheTokenIsCheckedBeforeAnUnknownUrlIsAnswered() = withServer(newManager(FakeEngineFactory())) {
        for (path in listOf("/v1/nope", "/v1/models/x/y", "/v1")) {
            val response = client.get(path)
            assertEquals(path, HttpStatusCode.Unauthorized, response.status)
            assertError(response.bodyAsText(), ErrorDetail.INVALID_API_KEY)
        }
        assertEquals(HttpStatusCode.Unauthorized, client.post("/v1/models").status)
    }

    @Test
    fun theDefaultListIsTheOneLoadedChatModelWithItsKindAndBackend() = withServer(modelsManager()) {
        val model = onlyModel()
        assertEquals("chat", model["kind"].asString)
        assertEquals("CPU", model["backend"].asString)
        assertEquals(listOf("text", "image", "audio"), model["input_modalities"].asJsonArray.map { it.asString })
        assertEquals(HttpStatusCode.OK, client.get("/v1/models/model", auth).status)
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/models/other", auth).status)
    }

    @Test
    fun anUnknownPathOutsideV1NeedsNoToken() = withServer(newManager(FakeEngineFactory())) {
        for (path in listOf("/elsewhere", "/")) {
            val response = client.get(path)
            assertEquals(path, HttpStatusCode.NotFound, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "unknown_url", "Unknown request URL: GET $path")
        }
    }

    @Test
    fun anEncodedV1PathStillNeedsATokenBeforeAnUnknownUrlIsAnswered() = withServer(newManager(FakeEngineFactory())) {
        for (path in listOf("/%76%31/nope", "/%76%31/models", "/v%31/nope")) {
            val response = client.get(path)
            assertEquals(path, HttpStatusCode.Unauthorized, response.status)
            assertError(response.bodyAsText(), ErrorDetail.INVALID_API_KEY)
        }
    }

    @Test
    fun anEncodedIdIsDecodedAndAnEmptyOrTrailingSlashIdIsNotAModel() = withModels(listOf(chatInfo("my model"))) {
        assertEquals(HttpStatusCode.OK, client.get("/v1/models/my%20model", auth).status)
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/models/missing/", auth).status)
        // An empty id is no model and no list: it is an unknown URL.
        val empty = client.get("/v1/models/", auth)
        assertEquals(HttpStatusCode.NotFound, empty.status)
        assertError(empty.bodyAsText(), "invalid_request_error", "unknown_url", "Unknown request URL: GET /v1/models/")
    }

    @Test
    fun theRoutesServeOnlyTheReadyModelsOfARealHostInMixedStates() {
        val registry = ModelRegistry(MemoryRegistryStore())
        val host = ModelHost(
            registry, MemoryReader { 64L * 1024 * 1024 * 1024 },
            chatFactory = { newManager(FakeEngineFactory()) },
            embeddingFactory = { EmbeddingModelManager(FakeEmbeddingFactory()) }
        ).also { it.pingAttempts = 1; it.gpuPingAttempts = 1 }
        registry.add(chatEntry("ready-chat", tmp.newFile("ready-chat.litertlm").absolutePath))
        registry.add(chatEntry("unloaded-chat", tmp.newFile("b.litertlm").absolutePath))
        registry.add(chatEntry("loading-chat", tmp.newFile("c.litertlm").absolutePath))
        registry.add(chatEntry("failed-chat", tmp.newFile("d.litertlm").absolutePath))
        registry.add(embeddingEntry("ready-embed", tmp.newFile("e.litertlm").absolutePath))
        runBlocking { host.load("ready-chat", null); host.load("ready-embed", null) }
        registry.setState("loading-chat", EntryState.LOADING)
        registry.setState("failed-chat", EntryState.FAILED, "nope")
        val server = OpenAIServer(chatSource = { newManager(FakeEngineFactory()) }, modelsSource = host::readyModels) { it == validToken }
        testApplication {
            application { with(server) { module() } }
            assertEquals(listOf("ready-chat", "ready-embed"), models()["data"].asJsonArray.map { it.asJsonObject["id"].asString })
            assertEquals(HttpStatusCode.OK, client.get("/v1/models/ready-embed", auth).status)
            for (id in listOf("unloaded-chat", "loading-chat", "failed-chat")) {
                assertEquals(id, HttpStatusCode.NotFound, client.get("/v1/models/$id", auth).status)
            }
        }
    }
}
