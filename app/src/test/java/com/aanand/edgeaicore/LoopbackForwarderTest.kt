package com.aanand.edgeaicore

import dev.architanand.courier.CancelHandle
import dev.architanand.courier.ForwardRequest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The forwarder against the app's real server on an ephemeral loopback port (never 8080): a streamed chat answer, an
 * embeddings answer and the model list go through it with the token read per request, only the three routes are sent, and a
 * cancel mid-stream closes the loopback connection so the server frees the inference slot (`/v1/load` drops to 0).
 * The library's own link against a fake relay is COUR-29's test; this is the app's half.
 */
class LoopbackForwarderTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val token = AtomicReference<String?>("good-token")
    private var server: OpenAIServer? = null
    private val client = OkHttpClient()

    @After
    fun stopServer() {
        server?.stop()
    }

    private fun modelFile(): String = File(tmp.newFolder(), "model.litertlm").also { it.createNewFile() }.absolutePath

    private fun chatManager(factory: FakeEngineFactory): AiEngineManager =
        newManager(factory).also { runBlocking { it.loadModel(modelFile(), "CPU") } }

    /** Starts the real server on port 0 over [chat] (and [embedding] when given); returns a forwarder to it that reads [token] per request. */
    private fun forwarderFor(chat: AiEngineManager, embedding: EmbeddingModelManager? = null): LoopbackForwarder {
        val entries = listOfNotNull(
            ModelEntry(id = "model", kind = EntryKind.CHAT, path = "", sizeBytes = 0, state = EntryState.READY),
            embedding?.let { ModelEntry(id = "emb", kind = EntryKind.EMBEDDING, path = "", sizeBytes = 0, dimension = 8, state = EntryState.READY) },
        )
        val router = ModelRouter({ id -> entries.firstOrNull { it.id == id } }, { id -> chat.takeIf { id == "model" } }, { id -> embedding.takeIf { id == "emb" } })
        val made = OpenAIServer(chatSource = { chat }, router = router, isValidToken = { it == "good-token" })
        made.start(port = 0)
        server = made
        val (host, port) = checkNotNull(made.boundAddress())
        assertEquals("127.0.0.1", host)
        return LoopbackForwarder({ token.get() }, baseUrl = "http://$host:$port")
    }

    /**
     * REFLECTION DEPENDENCY: `CancelHandle`'s constructor and `cancel()` are `internal` in the Courier library (its link makes and
     * fires them), so a test outside the library cannot call them. The test builds one by reflection and fires it by the mangled
     * name `cancel$...`. If the library renames or changes either, this test fails at once; the emulator run covers the real link.
     */
    private fun newCancel(): CancelHandle =
        CancelHandle::class.java.getDeclaredConstructor(Function0::class.java).newInstance({ }) as CancelHandle

    /** The library keeps `cancel()` internal (its link calls it); the test plays the link. */
    private fun CancelHandle.cancelNow() {
        javaClass.declaredMethods.single { it.name.startsWith("cancel$") && it.parameterCount == 0 }.invoke(this)
    }

    private fun request(method: String, path: String, body: String = "", cancel: CancelHandle = newCancel()) =
        ForwardRequest(method, path, "application/json", body.toByteArray(), cancel)

    private val chatBody = """{"model":"model","stream":true,"messages":[{"role":"user","content":"ping"}]}"""

    private fun loadCount(): Int {
        val port = server!!.boundAddress()!!.second
        val response = client.newCall(Request.Builder().url("http://127.0.0.1:$port/v1/load").header("Authorization", "Bearer good-token").build()).execute()
        val text = response.use { it.body.string() }
        return Regex("\"load\"\\s*:\\s*(\\d+)").find(text)!!.groupValues[1].toInt()
    }

    private fun waitUntil(what: String, check: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!check()) {
            if (System.nanoTime() > deadline) fail("timed out waiting for $what")
            Thread.yield()
        }
    }

    @Test
    fun aStreamedChatAnswerGoesThrough() {
        val forwarder = forwarderFor(chatManager(FakeEngineFactory(chunks = listOf("po", "ng"))))
        val response = forwarder.forward(request("POST", "/v1/chat/completions", chatBody))
        val text = response.body.use { it.readBytes().decodeToString() }
        assertEquals(200, response.status)
        assertTrue(response.contentType.startsWith("text/event-stream"))
        assertTrue(text.contains("po"))
        assertTrue(text.contains("[DONE]"))
    }

    @Test
    fun theModelListGoesThrough() {
        val forwarder = forwarderFor(chatManager(FakeEngineFactory()))
        val response = forwarder.forward(request("GET", "/v1/models"))
        val text = response.body.use { it.readBytes().decodeToString() }
        assertEquals(200, response.status)
        assertTrue(text.contains("\"model\""))
    }

    @Test
    fun anEmbeddingsAnswerGoesThrough() {
        val embedding = EmbeddingModelManager { ShapedEmbeddingEngine(dimension = 8) }
            .also { runBlocking { it.load(ModelEntry(id = "emb", kind = EntryKind.EMBEDDING, path = modelFile(), sizeBytes = 0, dimension = 8, state = EntryState.READY), null) } }
        val forwarder = forwarderFor(chatManager(FakeEngineFactory()), embedding)
        val response = forwarder.forward(request("POST", "/v1/embeddings", """{"model":"emb","input":"hello"}"""))
        val text = response.body.use { it.readBytes().decodeToString() }
        assertEquals(200, response.status)
        assertTrue(text.contains("\"embedding\""))
    }

    @Test
    fun theTokenIsReadPerRequestSoReplaceTokenTakesEffectOnTheNextOne() {
        val forwarder = forwarderFor(chatManager(FakeEngineFactory()))
        assertEquals(200, forwarder.forward(request("GET", "/v1/models")).also { it.body.close() }.status)
        token.set("replaced-token")
        assertEquals(401, forwarder.forward(request("GET", "/v1/models")).also { it.body.close() }.status)
        token.set(null)
        assertEquals(401, forwarder.forward(request("GET", "/v1/models")).also { it.body.close() }.status)
        token.set("good-token")
        assertEquals(200, forwarder.forward(request("GET", "/v1/models")).also { it.body.close() }.status)
    }

    @Test
    fun onlyTheThreeRoutesAreSent() {
        val forwarder = forwarderFor(chatManager(FakeEngineFactory()))
        for ((method, path) in listOf("GET" to "/v1/load", "GET" to "/health", "POST" to "/v1/models", "GET" to "/v1/chat/completions", "POST" to "/courier/v1/pair", "GET" to "/v1/models?x=1")) {
            try {
                forwarder.forward(request(method, path))
                fail("$method $path must not be forwarded")
            } catch (e: IOException) {
                assertEquals("route not allowed", e.message)
            }
        }
        // none of them reached the server: it holds nothing
        assertEquals(0, loadCount())
    }

    @Test
    fun aCancelMidStreamClosesTheCallAndFreesTheInferenceSlot() {
        val forwarder = forwarderFor(chatManager(FakeEngineFactory(hangUntilCancelled = true)))
        val cancel = newCancel()
        val failure = AtomicReference<Throwable?>()
        val worker = thread {
            try {
                forwarder.forward(request("POST", "/v1/chat/completions", chatBody, cancel)).body.use { it.readBytes() }
            } catch (e: IOException) {
                failure.set(e)
            }
        }
        waitUntil("the request to be held") { loadCount() == 1 }
        cancel.cancelNow()
        worker.join(10_000)
        assertFalse(worker.isAlive)
        assertNotNull("the cancelled call must end with an IOException", failure.get())
        waitUntil("the slot to be freed") { loadCount() == 0 }
    }

    @Test
    fun aRequestCancelledBeforeItStartsNeverReachesTheServer() {
        val forwarder = forwarderFor(chatManager(FakeEngineFactory()))
        val cancel = newCancel().also { it.cancelNow() }
        try {
            forwarder.forward(request("POST", "/v1/chat/completions", chatBody, cancel))
            fail("a cancelled request must not be answered")
        } catch (e: IOException) {
            // Canceled
        }
        assertEquals(0, loadCount())
    }
}
