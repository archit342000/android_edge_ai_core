package com.aanand.edgeaicore

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.server.application.ApplicationCall
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.sqrt

class EmbeddingRoutesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val token = "good-token"

    /** Requests that run beside the test body (the test host's block is not a coroutine scope). */
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)

    private fun entry(
        id: String, kind: EntryKind = EntryKind.EMBEDDING, state: EntryState = EntryState.READY, dimension: Int? = 8,
        inputs: InputModes = InputModes()
    ) = ModelEntry(id = id, kind = kind, path = "", sizeBytes = 0, dimension = dimension, state = state, inputs = inputs)

    /** A loaded embedding manager over [engine] for an entry of [dimension] values. */
    private fun loaded(engine: ShapedEmbeddingEngine, dimension: Int = 8): EmbeddingModelManager {
        val manager = EmbeddingModelManager { engine }
        val file = tmp.newFile().absolutePath
        runBlocking { manager.load(entry("e", dimension = dimension).copy(path = file), null) }
        return manager
    }

    private fun server(
        entries: List<ModelEntry>,
        managers: Map<String, EmbeddingModelManager>,
        chat: AiEngineManager? = null,
        onClientGone: (ApplicationCall, () -> Unit) -> DisposableHandle? = { _, _ -> null },
        videoDecoder: VideoFrameDecoder = VideoFrameDecoder.NONE
    ): OpenAIServer {
        val router = ModelRouter({ id -> entries.firstOrNull { it.id == id } }, { id -> chat.takeIf { id == "chat" } }, { id -> managers[id] })
        return OpenAIServer(chatSource = { chat ?: AiEngineManager(FakeEngineFactory()) }, router = router, onClientGone = onClientGone, videoDecoder = videoDecoder, isValidToken = { it == token })
    }

    private fun run(server: OpenAIServer, block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { with(server) { module() } }
        block()
    }

    private suspend fun ApplicationTestBuilder.embed(body: String, auth: Boolean = true): HttpResponse = client.post("/v1/embeddings") {
        if (auth) header(HttpHeaders.Authorization, "Bearer $token")
        header(HttpHeaders.ContentType, "application/json")
        setBody(body)
    }

    private fun json(response: String): JsonObject = JsonParser.parseString(response).asJsonObject

    private fun floats(item: com.google.gson.JsonElement): FloatArray = item.asJsonObject["embedding"].asJsonArray.map { it.asFloat }.toFloatArray()

    private fun norm(v: FloatArray) = sqrt(v.fold(0.0) { s, x -> s + x.toDouble() * x })

    private fun assertError(response: String, status: String, code: String, param: String?, message: String? = null) {
        val error = json(response)["error"].asJsonObject
        assertEquals(response, listOf("message", "type", "code", "param"), error.keySet().toList())
        assertEquals(response, status, error["type"].asString)
        assertEquals(response, code, error["code"].asString)
        if (param == null) assertTrue(response, error["param"].isJsonNull) else assertEquals(response, param, error["param"].asString)
        if (message != null) assertEquals(response, message, error["message"].asString)
    }

    private fun single(engine: ShapedEmbeddingEngine = ShapedEmbeddingEngine(), configure: EmbeddingModelManager.() -> Unit = {}): OpenAIServer {
        val manager = loaded(engine).also(configure)
        return server(listOf(entry("e")), mapOf("e" to manager))
    }

    /** A server whose embedding model `e` takes images and audio too. */
    private fun withMedia(engine: ShapedEmbeddingEngine = ShapedEmbeddingEngine()): OpenAIServer =
        server(listOf(entry("e", inputs = InputModes(image = true, audio = true))), mapOf("e" to loaded(engine)))

    private val mp4Part = """{"type":"video_url","video_url":{"url":"data:video/mp4;base64,AAAA"}}"""
    private val webmPart = """{"type":"video_url","video_url":{"url":"data:video/webm;base64,AAAA"}}"""

    /** A server whose embedding model `e` takes images, audio and so video, with [decoder] for the video. */
    private fun withVideo(
        engine: ShapedEmbeddingEngine = ShapedEmbeddingEngine(),
        decoder: VideoFrameDecoder = FakeVideoDecoder(),
        configure: EmbeddingModelManager.() -> Unit = {},
        onClientGone: (ApplicationCall, () -> Unit) -> DisposableHandle? = { _, _ -> null }
    ): OpenAIServer = server(
        listOf(entry("e", inputs = InputModes(image = true, audio = true))), mapOf("e" to loaded(engine).also(configure)),
        onClientGone = onClientGone, videoDecoder = decoder
    )

    private val pngPart = """{"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}}"""
    private val wavPart = """{"type":"input_audio","input_audio":{"data":"AAAA","format":"wav"}}"""

    @Test
    fun anImageItemGivesOneUnitVector() {
        val engine = ShapedEmbeddingEngine()
        run(withMedia(engine)) {
            val response = embed("""{"model":"e","input":[[$pngPart]]}""")
            assertEquals(HttpStatusCode.OK, response.status)
            val data = json(response.bodyAsText())["data"].asJsonArray
            assertEquals(1, data.size())
            assertEquals(1.0, norm(floats(data[0])), 1e-5)
            assertEquals(1, engine.partCalls.size)
            // InputData.Image compares its array by identity: check the bytes themselves
            assertArrayEquals(byteArrayOf(0, 0, 0), (engine.partCalls[0].single().single() as com.google.ai.edge.litertlm.InputData.Image).bytes)
        }
    }

    @Test
    fun anAudioItemGivesOneUnitVector() {
        val engine = ShapedEmbeddingEngine()
        run(withMedia(engine)) {
            val data = json(embed("""{"model":"e","input":[[$wavPart]]}""").bodyAsText())["data"].asJsonArray
            assertEquals(1, data.size())
            assertEquals(1.0, norm(floats(data[0])), 1e-5)
            val part = engine.partCalls.single().single().single()
            assertTrue(part is com.google.ai.edge.litertlm.InputData.Audio)
        }
    }

    @Test
    fun aTextPartAndAnImagePartReachTheEngineTogetherInOrder() {
        val engine = ShapedEmbeddingEngine()
        run(withMedia(engine)) {
            val response = embed("""{"model":"e","input":[[{"type":"text","text":"a cat"},$pngPart]]}""")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(1, json(response.bodyAsText())["data"].asJsonArray.size())
            val call = engine.partCalls.single()
            assertEquals(1, call.size)
            assertEquals(2, call[0].size)
            assertEquals(com.google.ai.edge.litertlm.InputData.Text("a cat"), call[0][0])
            assertTrue(call[0][1] is com.google.ai.edge.litertlm.InputData.Image)
        }
    }

    @Test
    fun aStringItemAndAPartsItemGiveTwoVectorsInOrder() {
        val engine = ShapedEmbeddingEngine()
        run(withMedia(engine)) {
            val data = json(embed("""{"model":"e","input":["a cat",[$pngPart]]}""").bodyAsText())["data"].asJsonArray
            assertEquals(listOf(0, 1), data.map { it.asJsonObject["index"].asInt })
            assertEquals(1.0, norm(floats(data[0])), 1e-5)
            assertEquals(1.0, norm(floats(data[1])), 1e-5)
            assertFalse(floats(data[0]).contentEquals(floats(data[1])))
            // base64 applies to a parts item like any other
            val cut = json(embed("""{"model":"e","input":[[$pngPart]],"encoding_format":"base64"}""").bodyAsText())
            assertTrue(cut["data"].asJsonArray[0].asJsonObject["embedding"].isJsonPrimitive)
        }
    }

    @Test
    fun anImageOrAudioPartToATextOnlyModelIs400UnsupportedInputWithoutAnEngineCall() {
        val engine = ShapedEmbeddingEngine()
        run(single(engine)) {
            for ((part, message) in listOf(pngPart to "Model does not support image input", wavPart to "Model does not support audio input")) {
                val response = embed("""{"model":"e","input":[[$part]]}""")
                assertEquals(HttpStatusCode.BadRequest, response.status)
                assertError(response.bodyAsText(), "invalid_request_error", "unsupported_input", "input", message)
            }
            assertTrue(engine.calls.isEmpty() && engine.partCalls.isEmpty())
        }
    }

    @Test
    fun aMalformedDataUrlOrBase64Is400InvalidRequestOnInput() {
        val engine = ShapedEmbeddingEngine()
        run(withMedia(engine)) {
            for (url in listOf("https://example.com/cat.png", "data:image/png;base64,AA*A", "data:image/png;base64,")) {
                val response = embed("""{"model":"e","input":[[{"type":"image_url","image_url":{"url":"$url"}}]]}""")
                assertEquals(url, HttpStatusCode.BadRequest, response.status)
                assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", "input")
                assertFalse(response.bodyAsText().contains("example.com"))
            }
            assertTrue(engine.partCalls.isEmpty())
        }
    }

    @Test
    fun aTooLongMediaItemIsTheSameInputTooLong400() {
        val engine = ShapedEmbeddingEngine(failure = { EmbeddingInputTooLongException() })
        run(withMedia(engine)) {
            val response = embed("""{"model":"e","input":[[$pngPart]]}""")
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", "input", "Input too long")
        }
    }

    @Test
    fun anItemTheEngineCannotDecodeIs400InputCouldNotBeDecoded() {
        val engine = ShapedEmbeddingEngine(failure = { EmbeddingMediaUndecodableException(RuntimeException("Failed to decode image")) })
        run(withMedia(engine)) {
            val response = embed("""{"model":"e","input":[[$pngPart]]}""")
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", "input", "Input could not be decoded")
            assertFalse(response.bodyAsText().contains("Failed to decode"))
        }
    }

    @Test
    fun aMediaEngineFailureIs500WithTheFixedMessage() {
        val engine = ShapedEmbeddingEngine(failure = { IllegalStateException("native detail") })
        run(withMedia(engine)) {
            val response = embed("""{"model":"e","input":[[$wavPart]]}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status)
            assertError(response.bodyAsText(), "server_error", "inference_failed", null, "Inference failed")
            assertFalse(response.bodyAsText().contains("native"))
        }
    }

    @Test
    fun oneStringGivesOneNormalisedVectorInTheOpenAiShape() = run(single()) {
        val response = embed("""{"model":"e","input":"hello"}""")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.headers[HttpHeaders.ContentType]!!.startsWith("application/json"))
        val body = json(response.bodyAsText())
        assertEquals(listOf("object", "data", "model", "usage"), body.keySet().toList())
        assertEquals("list", body["object"].asString)
        assertEquals("e", body["model"].asString)
        val usage = body["usage"].asJsonObject
        assertEquals(listOf("prompt_tokens", "total_tokens"), usage.keySet().toList())
        assertEquals(0, usage["prompt_tokens"].asInt)
        assertEquals(0, usage["total_tokens"].asInt)
        val data = body["data"].asJsonArray
        assertEquals(1, data.size())
        val item = data[0].asJsonObject
        assertEquals(listOf("object", "index", "embedding"), item.keySet().toList())
        assertEquals("embedding", item["object"].asString)
        assertEquals(0, item["index"].asInt)
        val vector = floats(item)
        assertEquals(8, vector.size)
        assertEquals(1.0, norm(vector), 1e-5)
    }

    @Test
    fun manyStringsComeBackInInputOrder() {
        val engine = ShapedEmbeddingEngine()
        run(single(engine)) {
            val body = json(embed("""{"model":"e","input":["one","two","three"]}""").bodyAsText())
            val data = body["data"].asJsonArray
            assertEquals(listOf(0, 1, 2), data.map { it.asJsonObject["index"].asInt })
            assertEquals(listOf(listOf("one", "two", "three")), engine.calls.toList())
            // Each vector belongs to its text
            val alone = json(embed("""{"model":"e","input":"two"}""").bodyAsText())["data"].asJsonArray[0]
            assertArrayEquals(floats(alone), floats(data[1]), 0f)
        }
    }

    @Test
    fun theEngineIsAskedForNormalisedVectorsAndNoCutByDefault() {
        val engine = ShapedEmbeddingEngine()
        run(single(engine)) {
            embed("""{"model":"e","input":"hello"}""")
            embed("""{"model":"e","input":"hello","dimensions":8}""")
            assertEquals(listOf(EmbeddingRequestOptions(normalize = true, outputSize = null)), engine.options.distinct())
            assertEquals(listOf(listOf("hello"), listOf("hello")), engine.calls.toList())
        }
    }

    @Test
    fun dimensionsCutTheVectorAndItStaysNormalised() {
        val engine = ShapedEmbeddingEngine(dimension = 768)
        val manager = loaded(engine, dimension = 768)
        run(server(listOf(entry("e", dimension = 768)), mapOf("e" to manager))) {
            val full = floats(json(embed("""{"model":"e","input":"hello"}""").bodyAsText())["data"].asJsonArray[0])
            for (size in listOf(128, 256, 512)) {
                val cut = floats(json(embed("""{"model":"e","input":"hello","dimensions":$size}""").bodyAsText())["data"].asJsonArray[0])
                assertEquals(size, cut.size)
                assertEquals(1.0, norm(cut), 1e-5)
                // The cut keeps the leading values (up to the renormalisation): same direction as the full vector's start
                val head = full.copyOf(size)
                val scale = norm(head)
                for (i in 0 until size) assertEquals((head[i] / scale).toDouble(), cut[i].toDouble(), 1e-5)
            }
            assertEquals(listOf(null, 128, 256, 512), engine.options.map { it.outputSize })
            assertEquals(768, floats(json(embed("""{"model":"e","input":"hello","dimensions":768}""").bodyAsText())["data"].asJsonArray[0]).size)
            // dimensions equal to the model's own length is no cut
            assertNull(engine.options.last().outputSize)
        }
    }

    @Test
    fun anUnsupportedDimensionIs400WithoutCallingTheEngine() {
        val engine = ShapedEmbeddingEngine(dimension = 768)
        val manager = loaded(engine, dimension = 768)
        run(server(listOf(entry("e", dimension = 768)), mapOf("e" to manager))) {
            val response = embed("""{"model":"e","input":"hello","dimensions":300}""")
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", "dimensions", "dimensions must be one of 128, 256, 512, 768")
            assertTrue(engine.calls.isEmpty())
        }
    }

    @Test
    fun base64IsTheSameVectorAsLittleEndianFloat32() {
        run(single()) {
            val asFloat = floats(json(embed("""{"model":"e","input":["a","b"]}""").bodyAsText())["data"].asJsonArray[1])
            val raw = embed("""{"model":"e","input":["a","b"],"encoding_format":"base64"}""").bodyAsText()
            // 32 bytes encode to 44 characters ending in one padding sign, written as a plain "=" and not as an escape
            assertTrue(raw, raw.contains("=\""))
            assertFalse(raw, raw.contains("u003d"))
            val body = json(raw)
            val encoded = body["data"].asJsonArray[1].asJsonObject["embedding"]
            assertTrue(encoded.isJsonPrimitive && encoded.asJsonPrimitive.isString)
            val bytes = Base64.getDecoder().decode(encoded.asString)
            assertEquals(8 * 4, bytes.size)
            val decoded = FloatArray(8)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(decoded)
            for (i in decoded.indices) assertEquals(asFloat[i].toDouble(), decoded[i].toDouble(), 1e-6)
        }
    }

    @Test
    fun theSameTextTwiceGivesTheSameVector() {
        run(single()) {
            val first = floats(json(embed("""{"model":"e","input":"same"}""").bodyAsText())["data"].asJsonArray[0])
            val second = floats(json(embed("""{"model":"e","input":"same"}""").bodyAsText())["data"].asJsonArray[0])
            assertArrayEquals(first, second, 1e-6f)
        }
    }

    @Test
    fun userAndUnknownFieldsAreIgnored() {
        run(single()) {
            val response = embed("""{"model":"e","input":"a","user":"someone","encoding_format":null,"dimensions":null,"extra":[1,2]}""")
            assertEquals(HttpStatusCode.OK, response.status)
        }
    }

    @Test
    fun noPrefixOrSpecialTextIsAddedToTheInput() {
        val engine = ShapedEmbeddingEngine()
        run(single(engine)) {
            embed("""{"model":"e","input":["task: search result | query: x"]}""")
            assertEquals(listOf(listOf("task: search result | query: x")), engine.calls.toList())
        }
    }

    @Test
    fun everyRefusedInputShapeIs400WithItsParamAndNoEngineCall() {
        val engine = ShapedEmbeddingEngine()
        run(single(engine)) {
            val tooMany = (1..65).joinToString(",") { "\"t\"" }
            val cases = listOf(
                """{"model":"e"}""" to "input", """{"model":"e","input":""}""" to "input", """{"model":"e","input":[]}""" to "input",
                """{"model":"e","input":[$tooMany]}""" to "input", """{"model":"e","input":5}""" to "input",
                """{"model":"e","input":[1,2]}""" to "input", """{"model":"e","input":[[1],[2]]}""" to "input",
                """{"model":"e","input":"a","encoding_format":"hex"}""" to "encoding_format"
            )
            for ((body, param) in cases) {
                val response = embed(body)
                assertEquals(body, HttpStatusCode.BadRequest, response.status)
                assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", param)
            }
            val tokens = embed("""{"model":"e","input":[1,2]}""")
            assertEquals("Token arrays are not supported", json(tokens.bodyAsText())["error"].asJsonObject["message"].asString)
            assertTrue(engine.calls.isEmpty())
        }
    }

    @Test
    fun aBadTokenIs401AndNothingElseHappens() {
        val engine = ShapedEmbeddingEngine()
        run(single(engine)) {
            val none = embed("""{"model":"e","input":"a"}""", auth = false)
            assertEquals(HttpStatusCode.Unauthorized, none.status)
            assertError(none.bodyAsText(), "authentication_error", "invalid_api_key", null)
            assertTrue(engine.calls.isEmpty())
        }
    }

    @Test
    fun anUnreadableBodyIs400InvalidRequestBodyAndNeverEchoesIt() {
        run(single()) {
            for (body in listOf("{not json", "", "null", "[1]", """{"model":{"a":1},"input":"secret"}""")) {
                val response = embed(body)
                assertEquals(body, HttpStatusCode.BadRequest, response.status)
                assertError(response.bodyAsText(), "invalid_request_error", "invalid_request_body", null, "Invalid request body")
                assertFalse(response.bodyAsText().contains("secret"))
            }
        }
    }

    @Test
    fun theModelErrorsComeBeforeTheInputErrors() {
        val entries = listOf(entry("e"), entry("c", kind = EntryKind.CHAT), entry("loading", state = EntryState.LOADING), entry("off", state = EntryState.UNLOADED))
        run(server(entries, mapOf("e" to loaded(ShapedEmbeddingEngine())))) {
            val bad = """"input":"""""
            val missing = embed("""{$bad}""")
            assertEquals(HttpStatusCode.BadRequest, missing.status)
            assertError(missing.bodyAsText(), "invalid_request_error", "invalid_request", "model", "model is required")
            val unknown = embed("""{"model":"nope",$bad}""")
            assertEquals(HttpStatusCode.NotFound, unknown.status)
            assertError(unknown.bodyAsText(), "invalid_request_error", "model_not_found", "model", "The model 'nope' does not exist")
            val chat = embed("""{"model":"c",$bad}""")
            assertEquals(HttpStatusCode.BadRequest, chat.status)
            assertError(chat.bodyAsText(), "invalid_request_error", "invalid_request", "model", "The model 'c' does not support this endpoint")
            val loading = embed("""{"model":"loading","input":"a"}""")
            assertEquals(HttpStatusCode.ServiceUnavailable, loading.status)
            assertEquals("5", loading.headers[HttpHeaders.RetryAfter])
            assertError(loading.bodyAsText(), "server_error", "model_not_loaded", "model")
            val off = embed("""{"model":"off","input":"a"}""")
            assertEquals(HttpStatusCode.ServiceUnavailable, off.status)
            assertNull(off.headers[HttpHeaders.RetryAfter])
            assertError(off.bodyAsText(), "server_error", "model_not_loaded", "model")
            // With a good model the input error shows
            assertEquals(HttpStatusCode.BadRequest, embed("""{"model":"e",$bad}""").status)
        }
    }

    @Test
    fun aModelUnloadedAfterTheRouteIs503ModelNotLoaded() {
        val manager = loaded(ShapedEmbeddingEngine())
        manager.close()
        run(server(listOf(entry("e")), mapOf("e" to manager))) {
            val response = embed("""{"model":"e","input":"a"}""")
            assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
            assertError(response.bodyAsText(), "server_error", "model_not_loaded", "model")
        }
    }

    @Test
    fun anEngineFailureIs500WithTheFixedMessageAndNoExceptionText() {
        val engine = ShapedEmbeddingEngine(failure = { IllegalStateException("native detail with secret input") })
        run(single(engine)) {
            val response = embed("""{"model":"e","input":"secret input"}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status)
            assertError(response.bodyAsText(), "server_error", "inference_failed", null, "Inference failed")
            assertFalse(response.bodyAsText().contains("secret"))
        }
    }

    @Test
    fun aTextTheEngineRefusesAsTooLongIs400InputTooLong() {
        val engine = ShapedEmbeddingEngine(failure = { EmbeddingInputTooLongException() })
        run(single(engine)) {
            val response = embed("""{"model":"e","input":"a"}""")
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", "input", "Input too long")
        }
    }

    @Test
    fun oneTooLongTextFailsTheWholeBatch() {
        val engine = ShapedEmbeddingEngine(failure = { items -> if (items.any { it.length > 5 }) EmbeddingInputTooLongException() else null })
        run(single(engine)) {
            assertEquals(HttpStatusCode.OK, embed("""{"model":"e","input":["short","tiny"]}""").status)
            val response = embed("""{"model":"e","input":["short","far too long text"]}""")
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "invalid_request", "input", "Input too long")
        }
    }

    @Test
    fun aMissingOrWrongContentTypeIsAnUnreadableBody() {
        run(single()) {
            val response = client.post("/v1/embeddings") {
                header(HttpHeaders.Authorization, "Bearer $token")
                header(HttpHeaders.ContentType, "text/plain")
                setBody("""{"model":"e","input":"a"}""")
            }
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "invalid_request_body", null)
        }
    }

    @Test
    fun aVectorOfTheWrongLengthIsAnEngineFailure() {
        // The model says 8 values; after the readiness check the engine returns 4: not sent to the client as if it were right.
        val manager = EmbeddingModelManager {
            object : EmbeddingModelEngine {
                private var pinged = false
                override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> {
                    val size = if (pinged) 4 else 8
                    pinged = true
                    return items.map { FloatArray(size) { 0.5f } }
                }
                override fun close() = Unit
            }
        }
        runBlocking { manager.load(entry("e").copy(path = tmp.newFile().absolutePath), null) }
        run(server(listOf(entry("e")), mapOf("e" to manager))) {
            val response = embed("""{"model":"e","input":"a"}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status)
            assertError(response.bodyAsText(), "server_error", "inference_failed", null)
        }
    }

    @Test
    fun aVectorOfAnotherLengthAndAWrongCountAreEngineFailures() {
        fun manager(cut: Int, count: Int) = EmbeddingModelManager {
            object : EmbeddingModelEngine {
                private var pinged = false
                override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> {
                    if (!pinged) { pinged = true; return items.map { FloatArray(8) { 0.5f } } }
                    return List(count) { FloatArray(cut) { 0.5f } }
                }
                override fun close() = Unit
            }
        }.also { runBlocking { it.load(entry("e").copy(path = tmp.newFile().absolutePath), null) } }
        // an 8-value model whose engine returns 6 values
        run(server(listOf(entry("e", dimension = 8)), mapOf("e" to manager(cut = 6, count = 1)))) {
            val response = embed("""{"model":"e","input":"a"}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status)
        }
        // two texts, one vector back
        run(server(listOf(entry("e", dimension = 8)), mapOf("e" to manager(cut = 8, count = 1)))) {
            val response = embed("""{"model":"e","input":["a","b"]}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status)
            assertError(response.bodyAsText(), "server_error", "inference_failed", null)
        }
    }

    @Test
    fun aModelThatIsNotAStringIsAnUnreadableBody() {
        run(single()) {
            for (model in listOf("5", "true", "[\"e\"]", "{\"a\":1}")) {
                val response = embed("""{"model":$model,"input":"a"}""")
                assertEquals(model, HttpStatusCode.BadRequest, response.status)
                assertError(response.bodyAsText(), "invalid_request_error", "invalid_request_body", null)
            }
            assertEquals(HttpStatusCode.BadRequest, embed("""{"model":null,"input":"a"}""").status)
        }
    }

    @Test
    fun aNonFiniteValueIsAnEngineFailureNotAnUnreadableBody() {
        val manager = EmbeddingModelManager {
            object : EmbeddingModelEngine {
                private var pinged = false
                override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> {
                    val value = if (pinged) Float.NaN else 0.5f
                    pinged = true
                    return items.map { FloatArray(8) { value } }
                }
                override fun close() = Unit
            }
        }
        runBlocking { manager.load(entry("e").copy(path = tmp.newFile().absolutePath), null) }
        run(server(listOf(entry("e")), mapOf("e" to manager))) {
            val response = embed("""{"model":"e","input":"a"}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status)
            assertError(response.bodyAsText(), "server_error", "inference_failed", null)
        }
    }

    @Test
    fun aFullQueueIs503ServerBusyWithRetryAfter() {
        val gate = CountDownLatch(1)
        val engine = ShapedEmbeddingEngine(gate = gate)
        val manager = loaded(engine).also { it.maxHeldRequests = 1 }
        run(server(listOf(entry("e")), mapOf("e" to manager))) {
            val first = scope.async { embed("""{"model":"e","input":"a"}""") }
            waitUntil { engine.calls.size >= 1 }
            val refused = embed("""{"model":"e","input":"b"}""")
            assertEquals(HttpStatusCode.ServiceUnavailable, refused.status)
            assertEquals("5", refused.headers[HttpHeaders.RetryAfter])
            assertError(refused.bodyAsText(), "server_error", "server_busy", null, "Server busy")
            gate.countDown()
            assertEquals(HttpStatusCode.OK, first.await().status)
        }
    }

    @Test
    fun aWaitThatPassesTheQueueLimitIs503ServerBusy() {
        val gate = CountDownLatch(1)
        val engine = ShapedEmbeddingEngine(gate = gate)
        val manager = loaded(engine).also { it.queueWaitMs = 150 }
        run(server(listOf(entry("e")), mapOf("e" to manager))) {
            val first = scope.async { embed("""{"model":"e","input":"a"}""") }
            waitUntil { engine.calls.size >= 1 }
            val waited = embed("""{"model":"e","input":"b"}""")
            assertEquals(HttpStatusCode.ServiceUnavailable, waited.status)
            assertEquals("5", waited.headers[HttpHeaders.RetryAfter])
            assertError(waited.bodyAsText(), "server_error", "server_busy", null)
            gate.countDown()
            first.await()
        }
    }

    @Test
    fun anEmbeddingFinishesWhileTheChatModelIsHeld() {
        val factory = FakeEngineFactory(hangUntilCancelled = true)
        val chat = newManager(factory)
        runBlocking { chat.loadModel(java.io.File(tmp.newFolder(), "chat.litertlm").also { it.createNewFile() }.absolutePath, "CPU") }
        val chatId = requireNotNull(chat.loadedModel).id
        val manager = loaded(ShapedEmbeddingEngine())
        val entries = listOf(entry("e"), entry(chatId, kind = EntryKind.CHAT))
        val leave = AtomicReference<(() -> Unit)?>(null)
        val watch: (ApplicationCall, () -> Unit) -> DisposableHandle? = { call, onGone ->
            if (call.request.local.uri.endsWith("/chat/completions")) leave.set(onGone)
            null
        }
        val router = ModelRouter({ id -> entries.firstOrNull { it.id == id } }, { id -> chat.takeIf { id == chatId } }, { id -> manager.takeIf { id == "e" } })
        val server = OpenAIServer(chatSource = { chat }, router = router, onClientGone = watch, isValidToken = { it == token })
        run(server) {
            val generation = scope.async {
                client.post("/v1/chat/completions") {
                    header(HttpHeaders.Authorization, "Bearer $token")
                    header(HttpHeaders.ContentType, "application/json")
                    setBody("""{"model":"$chatId","messages":[{"role":"user","content":"hi"}]}""")
                }
            }
            waitUntil { factory.engine.conversations.firstOrNull()?.sent == 1 }
            // The chat generation holds its engine's lock; the embedding model has its own
            val response = embed("""{"model":"e","input":"hello"}""")
            assertEquals(HttpStatusCode.OK, response.status)
            assertFalse(generation.isCompleted)
            leave.get()!!.invoke()
            generation.await()
        }
    }

    @Test
    fun aClientThatLeavesWhileWaitingForTheModelLeavesTheQueue() {
        val gate = CountDownLatch(1)
        val engine = ShapedEmbeddingEngine(gate = gate)
        val manager = loaded(engine)
        val leave = AtomicReference<(() -> Unit)?>(null)
        val watch: (ApplicationCall, () -> Unit) -> DisposableHandle? = { call, onGone ->
            // Only the second request is watched: the test fires its callback
            if (call.request.local.uri.endsWith("/embeddings") && engine.calls.size >= 1) leave.set(onGone)
            null
        }
        run(server(listOf(entry("e")), mapOf("e" to manager), onClientGone = watch)) {
            val first = scope.async { embed("""{"model":"e","input":"first"}""") }
            waitUntil { engine.calls.size >= 1 }
            val second = scope.async { embed("""{"model":"e","input":"second"}""") }
            waitUntil { leave.get() != null }
            leave.get()!!.invoke()
            second.await()
            gate.countDown()
            assertEquals(HttpStatusCode.OK, first.await().status)
            assertEquals(listOf(listOf("first")), engine.calls.toList())
        }
    }


    @Test
    fun aFiveSecondVideoGivesOneUnitVectorFromFiveFramesInTimeOrder() {
        val engine = ShapedEmbeddingEngine()
        run(withVideo(engine, FakeVideoDecoder(frames = 5))) {
            val response = embed("""{"model":"e","input":[[$mp4Part]]}""")
            assertEquals(HttpStatusCode.OK, response.status)
            val data = json(response.bodyAsText())["data"].asJsonArray
            assertEquals(1, data.size())
            assertEquals(1.0, norm(floats(data[0])), 1e-5)
            val parts = engine.partCalls.single().single()
            assertEquals(listOf<Byte>(0, 1, 2, 3, 4), parts.map { (it as com.google.ai.edge.litertlm.InputData.Image).bytes.single() })
            assertEquals(VideoSampling.VISION_TOKENS_PER_FRAME, engine.partOptions.single().visionTokensPerImage)
        }
    }

    @Test
    fun textBesideAVideoKeepsItsPlace() {
        val engine = ShapedEmbeddingEngine()
        run(withVideo(engine, FakeVideoDecoder(frames = 2))) {
            val response = embed("""{"model":"e","input":[[{"type":"text","text":"task"},$mp4Part,{"type":"text","text":"end"}]]}""")
            assertEquals(HttpStatusCode.OK, response.status)
            val parts = engine.partCalls.single().single()
            assertEquals(listOf("Text", "Image", "Image", "Text"), parts.map { it.javaClass.simpleName })
        }
    }

    @Test
    fun twoVideosOfOneItemGetEightFramesEach() {
        val decoder = FakeVideoDecoder(frames = 30)
        val engine = ShapedEmbeddingEngine()
        run(withVideo(engine, decoder)) {
            assertEquals(HttpStatusCode.OK, embed("""{"model":"e","input":[[$mp4Part,$mp4Part]]}""").status)
            assertEquals(listOf(8, 8), decoder.maxFramesAsked.toList())
            assertEquals(16, engine.partCalls.single().single().size)
        }
    }

    @Test
    fun aPlainImageItemBesideAVideoKeepsItsDefaultCostAndTheAnswerKeepsTheOrder() {
        val engine = ShapedEmbeddingEngine()
        run(withVideo(engine, FakeVideoDecoder(frames = 3))) {
            val together = json(embed("""{"model":"e","input":[[$pngPart],[$mp4Part]]}""").bodyAsText())["data"].asJsonArray
            assertEquals(listOf(0, 1), together.map { it.asJsonObject["index"].asInt })
            assertEquals(2, engine.partCalls.size)
            assertEquals(null, engine.partOptions[0].visionTokensPerImage)
            assertEquals(VideoSampling.VISION_TOKENS_PER_FRAME, engine.partOptions[1].visionTokensPerImage)
            // item 0 is the same vector as when the image is sent alone
            val alone = json(embed("""{"model":"e","input":[[$pngPart]]}""").bodyAsText())["data"].asJsonArray
            assertArrayEquals(floats(alone[0]), floats(together[0]), 1e-6f)
        }
    }

    @Test
    fun aVideoTheDecoderRefusesIs400UnsupportedInputAndTheEngineIsNeverCalled() {
        val engine = ShapedEmbeddingEngine()
        run(withVideo(engine, FakeVideoDecoder(failure = VideoUnsupportedException()))) {
            val response = embed("""{"model":"e","input":[[$mp4Part]]}""")
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "unsupported_input", "input", "Video must be an MP4 the phone can decode")
            assertTrue(engine.partCalls.isEmpty())
        }
    }

    @Test
    fun anUnexpectedDecoderFailureIs500WithTheFixedMessage() {
        run(withVideo(decoder = FakeVideoDecoder(failure = IllegalStateException("secret detail")))) {
            val response = embed("""{"model":"e","input":[[$mp4Part]]}""")
            assertEquals(HttpStatusCode.InternalServerError, response.status)
            assertError(response.bodyAsText(), "server_error", "inference_failed", null)
            assertFalse(response.bodyAsText().contains("secret"))
        }
    }

    @Test
    fun aVideoForAModelWithoutImageInputOrOfAnotherContainerIsUnsupportedInput() {
        run(single()) {
            val response = embed("""{"model":"e","input":[[$mp4Part]]}""")
            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertError(response.bodyAsText(), "invalid_request_error", "unsupported_input", "input", "Model does not support video input")
        }
        val decoder = FakeVideoDecoder()
        run(withVideo(decoder = decoder)) {
            val response = embed("""{"model":"e","input":[[$webmPart]]}""")
            assertError(response.bodyAsText(), "invalid_request_error", "unsupported_input", "input", "Video must be an MP4")
            assertTrue(decoder.videos.isEmpty())
        }
    }

    @Test
    fun theDecodeRunsInsideTheHeldSlotSoAFullCapRefusesAtOnce() {
        val gate = CountDownLatch(1)
        val decoder = FakeVideoDecoder(gate = gate)
        run(withVideo(decoder = decoder, configure = { maxHeldRequests = 1 })) {
            val first = scope.async { embed("""{"model":"e","input":[[$mp4Part]]}""") }
            waitUntil { decoder.videos.size >= 1 }
            val started = System.currentTimeMillis()
            val refused = embed("""{"model":"e","input":"b"}""")
            assertEquals(HttpStatusCode.ServiceUnavailable, refused.status)
            assertError(refused.bodyAsText(), "server_error", "server_busy", null)
            assertTrue("refused before the decode finished", System.currentTimeMillis() - started < 5_000)
            assertEquals(1, decoder.videos.size)
            gate.countDown()
            assertEquals(HttpStatusCode.OK, first.await().status)
        }
    }

    @Test
    fun theDecodeHoldsTheModelsLockSoAWaitingCallTimesOut() {
        val gate = CountDownLatch(1)
        val decoder = FakeVideoDecoder(gate = gate)
        run(withVideo(decoder = decoder, configure = { queueWaitMs = 150 })) {
            val first = scope.async { embed("""{"model":"e","input":[[$mp4Part]]}""") }
            waitUntil { decoder.videos.size >= 1 }
            val waited = embed("""{"model":"e","input":"b"}""")
            assertEquals(HttpStatusCode.ServiceUnavailable, waited.status)
            assertError(waited.bodyAsText(), "server_error", "server_busy", null)
            gate.countDown()
            first.await()
        }
    }

    @Test
    fun aClientThatLeavesDuringTheFirstVideoStopsTheLoopBeforeTheSecond() {
        val gate = CountDownLatch(1)
        val decoder = FakeVideoDecoder(gate = gate)
        val engine = ShapedEmbeddingEngine()
        val leave = AtomicReference<(() -> Unit)?>(null)
        val watch: (ApplicationCall, () -> Unit) -> DisposableHandle? = { _, onGone ->
            leave.set(onGone)
            null
        }
        run(withVideo(engine, decoder, onClientGone = watch)) {
            val request = scope.async { embed("""{"model":"e","input":[[$mp4Part],[$mp4Part]]}""") }
            waitUntil { decoder.videos.size >= 1 && leave.get() != null }
            leave.get()!!.invoke()
            gate.countDown()
            request.await()
            // the decode that was running finished; nothing else was decoded or embedded
            assertEquals(1, decoder.videos.size)
            assertTrue(engine.partCalls.isEmpty())
        }
    }

    @Test
    fun aRequestWithoutVideoNeverTouchesTheDecoder() {
        val decoder = FakeVideoDecoder()
        run(withVideo(decoder = decoder)) {
            assertEquals(HttpStatusCode.OK, embed("""{"model":"e","input":[[$pngPart]]}""").status)
            assertTrue(decoder.videos.isEmpty())
        }
    }

    private suspend fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not reached" }
            kotlinx.coroutines.delay(10)
        }
    }

}
