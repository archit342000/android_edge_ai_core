package com.aanand.edgeaicore

import com.google.gson.Gson
import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAIModelsTest {
    @Test
    fun testSerialization() {
        val request = ChatCompletionRequest(
            model = "gemma",
            messages = listOf(
                ChatMessage("user", JsonPrimitive("Hello"))
            )
        )
        val gson = Gson()
        val json = gson.toJson(request)
        // Check if json contains "Hello"
        assert(json.contains("Hello"))
        assert(json.contains("user"))
        assert(json.contains("gemma"))
    }

    @Test
    fun tokenUsageForAFreshConversationHasNoCachedTokens() {
        val usage = TokenUsage.from(prefillTokens = 12, decodeTokens = 5, kvTokenCount = 17)
        assertEquals(TokenUsage(promptTokens = 12, completionTokens = 5, cachedTokens = 0), usage)
        assertEquals(17, usage.totalTokens)
    }

    @Test
    fun tokenUsageForAReusedConversationCountsCachedTokensInThePrompt() {
        val usage = TokenUsage.from(prefillTokens = 4, decodeTokens = 6, kvTokenCount = 30)
        assertEquals(20, usage.cachedTokens)
        assertEquals(24, usage.promptTokens)
        assertEquals(30, usage.totalTokens)
    }

    @Test
    fun tokenUsageClampsANegativeCachedDifference() {
        val usage = TokenUsage.from(prefillTokens = 10, decodeTokens = 10, kvTokenCount = 5)
        assertEquals(0, usage.cachedTokens)
        assertEquals(10, usage.promptTokens)
    }

    @Test
    fun requestParsesStreamOptionsIncludeUsage() {
        val request = Gson().fromJson(
            """{"messages":[{"role":"user","content":"hi"}],"stream":true,"stream_options":{"include_usage":true}}""",
            ChatCompletionRequest::class.java
        )
        assertEquals(true, request.stream_options?.include_usage)
        val plain = Gson().fromJson("""{"messages":[{"role":"user","content":"hi"}]}""", ChatCompletionRequest::class.java)
        assertEquals(null, plain.stream_options)
    }

    @Test
    fun usageSerialisesWithCachedTokenDetails() {
        val json = Gson().toJson(TokenUsage(promptTokens = 24, completionTokens = 6, cachedTokens = 20).toUsage())
        assertTrue(json.contains("\"prompt_tokens\":24"))
        assertTrue(json.contains("\"total_tokens\":30"))
        assertTrue(json.contains("\"cached_tokens\":20"))
    }

    @Test
    fun aChunkWithoutUsageHasNoUsageKeyAndTheUsageChunkHasEmptyChoices() {
        val delta = ChunkDelta(content = "x")
        val plain = Gson().toJson(
            ChatCompletionChunk(id = "a", created = 1, model = "m", choices = listOf(ChunkChoice(0, delta, null)))
        )
        assertFalse(plain.contains("usage"))
        val last = Gson().toJson(
            ChatCompletionChunk(id = "a", created = 1, model = "m", choices = emptyList(), usage = TokenUsage(2, 1, 0).toUsage())
        )
        assertTrue(last.contains("\"choices\":[]"))
        assertTrue(last.contains("\"usage\""))
    }

    @Test
    fun requestParsesTheGenerationLimitFields() {
        val request = Gson().fromJson(
            """{"messages":[{"role":"user","content":"hi"}],"max_tokens":5,"max_completion_tokens":9,"presence_penalty":0.5,"frequency_penalty":-1,"seed":42}""",
            ChatCompletionRequest::class.java
        )
        assertEquals(5, request.max_tokens)
        assertEquals(9, request.max_completion_tokens)
        assertEquals(0.5, request.presence_penalty!!, 0.0)
        assertEquals(-1.0, request.frequency_penalty!!, 0.0)
        assertEquals(42, request.seed)
        assertEquals(9, request.maxOutputTokens)
    }

    @Test
    fun healthResponseIsTheStatusAlone() {
        // 4.0.0 break: no backend in the health answer (it is in each /v1/models entry)
        assertEquals("""{"status":"ok"}""", Gson().toJson(HealthResponse("ok")))
    }

    @Test
    fun loadResponseHasTheTotalAndTheCountOfEachModelInOrder() {
        assertEquals("""{"load":1,"models":{"b":1,"a":0}}""", Gson().toJson(LoadResponse(1, linkedMapOf("b" to 1, "a" to 0))))
    }

    @Test
    fun requestParsesToolsToolChoiceResponseFormatAndReasoningEffort() {
        val request = Gson().fromJson(
            """{"messages":[{"role":"user","content":"hi"}],
               "tools":[{"type":"function","function":{"name":"get_weather","description":"d","parameters":{"type":"object"}}}],
               "tool_choice":"auto","reasoning_effort":"high",
               "response_format":{"type":"json_schema","json_schema":{"name":"p","schema":{"type":"object"}}}}""",
            ChatCompletionRequest::class.java
        )
        assertEquals("get_weather", request.tools!![0].function!!.name)
        assertEquals("auto", request.tool_choice!!.asString)
        assertEquals("high", request.reasoning_effort)
        assertEquals("json_schema", request.response_format!!.type)
        assertEquals(true, request.response_format!!.json_schema!!.schema!!.isJsonObject)
    }

    @Test
    fun anAssistantToolCallTurnAndAToolResultParse() {
        val request = Gson().fromJson(
            """{"messages":[
                 {"role":"assistant","content":null,"tool_calls":[{"id":"call_1","type":"function","function":{"name":"f","arguments":"{\"a\":1}"}}]},
                 {"role":"tool","tool_call_id":"call_1","content":"{\"ok\":true}"}]}""",
            ChatCompletionRequest::class.java
        )
        // Gson parses "content": null as JsonNull; the engine treats it as absent
        assertTrue(request.messages[0].content == null || request.messages[0].content!!.isJsonNull)
        assertEquals("call_1", request.messages[0].tool_calls!![0].id)
        assertEquals("""{"a":1}""", request.messages[0].tool_calls!![0].function!!.arguments)
        assertEquals("call_1", request.messages[1].tool_call_id)
    }

    @Test
    fun aToolCallResponseSerialisesWithNullContent() {
        val message = ChatMessageResponse("assistant", null, listOf(ToolCallDto(0, "call_1", "function", FunctionCallDto("f", "{}"))), "thinking")
        val json = Gson().toJson(message)
        assertFalse(json, json.contains("\"content\""))
        assertTrue(json, json.contains("\"tool_calls\"") && json.contains("\"reasoning_content\":\"thinking\""))
    }

    @Test
    fun finishReasonPrefersToolCallsThenLengthThenStop() {
        assertEquals("tool_calls", FinishReason.of(true, 99, 5))
        assertEquals("length", FinishReason.of(false, 5, 5))
        assertEquals("length", FinishReason.of(false, 9, 5))
        assertEquals("stop", FinishReason.of(false, 4, 5))
        assertEquals("stop", FinishReason.of(false, 500, null))
    }

    @Test
    fun aStoppedReplyHasFinishReasonStop() {
        assertEquals("stop", FinishReason.of(false, 5, 5, stoppedBySequence = true))
        assertEquals("tool_calls", FinishReason.of(true, 5, 5, stoppedBySequence = true))
    }

    private val errorGson = com.google.gson.GsonBuilder().registerTypeAdapter(ErrorDetail::class.java, ErrorDetailAdapter()).setPrettyPrinting().create()

    @Test
    fun anErrorResponseHasTheFourFieldsInOrderWithANullParam() {
        val json = errorGson.toJson(ErrorResponse(ErrorDetail.SERVER_BUSY))
        val root = com.google.gson.JsonParser.parseString(json).asJsonObject
        assertEquals(setOf("error"), root.keySet())
        val error = root["error"].asJsonObject
        assertEquals(listOf("message", "type", "code", "param"), error.keySet().toList())
        assertTrue(json, error["param"].isJsonNull)
        assertEquals("Server busy", error["message"].asString)
    }

    @Test
    fun theErrorAdapterReadsWhatItWritesAndSkipsUnknownFields() {
        val detail = ErrorDetail("m", "t", "c", "p")
        assertEquals(ErrorResponse(detail), errorGson.fromJson(errorGson.toJson(ErrorResponse(detail)), ErrorResponse::class.java))
        val withNull = errorGson.fromJson(errorGson.toJson(ErrorResponse(ErrorDetail.INVALID_API_KEY)), ErrorResponse::class.java)
        assertEquals(ErrorResponse(ErrorDetail.INVALID_API_KEY), withNull)
        val extra = errorGson.fromJson("""{"error":{"message":"m","extra":{"a":1},"type":"t","code":"c","param":null}}""", ErrorResponse::class.java)
        assertEquals(ErrorDetail("m", "t", "c", null), extra.error)
    }

    @Test
    fun otherTypesStillOmitNullFields() {
        val json = Gson().newBuilder().registerTypeAdapter(ErrorDetail::class.java, ErrorDetailAdapter()).create().toJson(HealthResponse("ok"))
        assertFalse(json, json.contains("backend"))
    }

    @Test
    fun theCatalogueMapsEveryErrorToItsTypeCodeAndMessage() {
        val expected = listOf(
            Triple(ErrorDetail.INVALID_API_KEY, "authentication_error" to "invalid_api_key", "Invalid or missing API key"),
            Triple(ErrorDetail.INVALID_REQUEST_BODY, "invalid_request_error" to "invalid_request_body", "Invalid request body"),
            Triple(ErrorDetail.NO_USER_MESSAGE, "invalid_request_error" to "invalid_request", "messages must include a non-system message"),
            Triple(ErrorDetail.IMAGE_UNSUPPORTED, "invalid_request_error" to "unsupported_input", "Model does not support image input"),
            Triple(ErrorDetail.AUDIO_UNSUPPORTED, "invalid_request_error" to "unsupported_input", "Model does not support audio input"),
            Triple(ErrorDetail.BAD_REQUEST, "invalid_request_error" to "bad_request", "Bad request"),
            Triple(ErrorDetail.MODEL_NOT_LOADED, "server_error" to "model_not_loaded", "Model not loaded"),
            Triple(ErrorDetail.SERVER_BUSY, "server_error" to "server_busy", "Server busy"),
            Triple(ErrorDetail.GENERATION_TIMEOUT, "server_error" to "generation_timeout", "Generation timed out"),
            Triple(ErrorDetail.INFERENCE_FAILED, "server_error" to "inference_failed", "Inference failed"),
            Triple(ErrorDetail.USAGE_UNAVAILABLE, "server_error" to "usage_unavailable", "Token usage unavailable"),
            Triple(ErrorDetail.EMPTY_RESPONSE, "server_error" to "empty_response", "Empty response from model")
        )
        for ((detail, typeAndCode, message) in expected) {
            assertEquals(message, detail.message)
            assertEquals(message, typeAndCode, detail.type to detail.code)
            assertEquals(message, null, detail.param)
        }
        assertEquals(ErrorDetail("x", "invalid_request_error", "invalid_request"), ErrorDetail.invalidRequest("x"))
    }

    @Test
    fun theModelErrorsNameTheModelFieldAndTheIdTheClientSent() {
        assertEquals(ErrorDetail("model is required", "invalid_request_error", "invalid_request", "model"), ErrorDetail.MODEL_REQUIRED)
        assertEquals("model_not_found", ErrorDetail.MODEL_NOT_FOUND.code)
        assertEquals("invalid_request_error", ErrorDetail.MODEL_NOT_FOUND.type)
        assertEquals("model", ErrorDetail.MODEL_NOT_FOUND.param)
        assertEquals(
            ErrorDetail("The model 'x' does not exist", "invalid_request_error", "model_not_found", "model"),
            ErrorDetail.modelNotFound("x")
        )
        assertEquals(
            ErrorDetail("The model 'e' does not support this endpoint", "invalid_request_error", "invalid_request", "model"),
            ErrorDetail.modelWrongKind("e")
        )
        // each is one JSON body with param "model", as the route sends it
        val json = ErrorResponse(ErrorDetail.modelNotFound("x")).let {
            Gson().newBuilder().registerTypeAdapter(ErrorDetail::class.java, ErrorDetailAdapter()).create().toJson(it)
        }
        assertTrue(json, json.contains("\"param\":\"model\""))
    }

    @Test
    fun ofMapsKnownExceptionsToTheirEntriesAndNothingElse() {
        val fallback = ErrorDetail.BAD_REQUEST
        assertEquals(ErrorDetail.SERVER_BUSY, ErrorDetail.of(EngineBusyException(), fallback))
        assertEquals(ErrorDetail.GENERATION_TIMEOUT, ErrorDetail.of(GenerationTimeoutException(), fallback))
        assertEquals(ErrorDetail.USAGE_UNAVAILABLE, ErrorDetail.of(UsageUnavailableException(IllegalStateException("x")), fallback))
        assertEquals(ErrorDetail.MODEL_NOT_LOADED, ErrorDetail.of(ModelNotLoadedException(), fallback))
        assertEquals(fallback, ErrorDetail.of(IllegalStateException("Model not loaded"), fallback))
    }

    private fun capabilitiesOf() = ModelCapabilityFlags(vision = true, audio = false, tools = true, thinking = false)

    @Test
    fun aModelEntrySerialisesExactlyTheDocumentedKeys() {
        val entry = ModelInfo(
            id = "m", created = 5L, context_length = 4096, max_context_length = 8192,
            dynamic_context = true, capabilities = capabilitiesOf()
        )
        val json = com.google.gson.JsonParser.parseString(Gson().toJson(entry)).asJsonObject
        assertEquals(
            // kind and input_modalities are new in this change (additive); backend is new too but null here, so omitted.
            listOf("id", "object", "created", "owned_by", "kind", "input_modalities", "context_length", "max_context_length", "dynamic_context", "capabilities"),
            json.keySet().toList()
        )
        assertEquals("model", json["object"].asString)
        assertEquals(5L, json["created"].asLong)
        assertEquals(4096, json["context_length"].asInt)
        assertEquals(8192, json["max_context_length"].asInt)
        assertTrue(json["dynamic_context"].asBoolean)
        assertEquals(listOf("vision", "audio", "tools", "thinking"), json["capabilities"].asJsonObject.keySet().toList())
        assertTrue(json["capabilities"].asJsonObject["vision"].asBoolean)
        assertFalse(json["capabilities"].asJsonObject["audio"].asBoolean)
    }

    @Test
    fun unknownContextFieldsAreOmitted() {
        val json = com.google.gson.JsonParser.parseString(Gson().toJson(ModelInfo(id = "m", created = 1L))).asJsonObject
        assertFalse(json.has("context_length"))
        assertFalse(json.has("max_context_length"))
        assertTrue(json.has("dynamic_context"))
    }

    @Test
    fun anEmptyModelListSerialisesAsAnEmptyArray() {
        assertEquals("""{"object":"list","data":[]}""", Gson().toJson(ModelListResponse(data = emptyList())))
    }

    @Test
    fun aModelEntryIsBuiltFromTheLoadedSnapshot() {
        val caps = FULL_LLM.copy(maxContextTokens = 4096, dynamicContext = true, supportsThinking = false)
        val info = ModelInfo.from(LoadedModel("id", 9L, 2048, caps, vision = true, audio = false))
        assertEquals(ModelInfo(
            id = "id", created = 9L, input_modalities = listOf("text", "image"), context_length = 2048, max_context_length = 4096, dynamic_context = true,
            capabilities = ModelCapabilityFlags(vision = true, audio = false, tools = true, thinking = false)
        ), info)
        assertEquals(null, ModelInfo.from(LoadedModel("id", 9L, null, FULL_LLM, vision = false, audio = false)).max_context_length)
    }

    @Test
    fun aChatEntryNamesItsKindInputsAndBackend() {
        val info = ModelInfo.from(LoadedModel("id", 9L, 2048, FULL_LLM, vision = true, audio = true), "GPU")
        val json = com.google.gson.JsonParser.parseString(Gson().toJson(info)).asJsonObject
        assertEquals("chat", json["kind"].asString)
        assertEquals(listOf("text", "image", "audio"), json["input_modalities"].asJsonArray.map { it.asString })
        assertEquals("GPU", json["backend"].asString)
        assertFalse(json.has("dimensions"))
        assertFalse(json.has("supported_dimensions"))
        val textOnly = ModelInfo.from(LoadedModel("id", 9L, null, FULL_LLM, vision = false, audio = false), "CPU")
        assertEquals(listOf("text"), textOnly.input_modalities)
    }

    @Test
    fun anEmbeddingEntrySerialisesItsDimensionsAndNoChatFields() {
        val info = ModelInfo.fromEmbedding("embeddinggemma", 7L, "CPU", InputModes(), 768)
        val json = com.google.gson.JsonParser.parseString(Gson().toJson(info)).asJsonObject
        assertEquals(
            listOf("id", "object", "created", "owned_by", "kind", "input_modalities", "backend", "dimensions", "supported_dimensions"),
            json.keySet().toList()
        )
        assertEquals("embedding", json["kind"].asString)
        assertEquals(listOf("text"), json["input_modalities"].asJsonArray.map { it.asString })
        assertEquals("CPU", json["backend"].asString)
        assertEquals(768, json["dimensions"].asInt)
        assertEquals(listOf(768, 512, 256, 128), json["supported_dimensions"].asJsonArray.map { it.asInt })
    }

    @Test
    fun anEmbeddingModelWithImageInputAlsoListsVideoAfterAudio() {
        fun modalities(inputs: InputModes) = ModelInfo.fromEmbedding("e", 1L, "CPU", inputs, 768).input_modalities
        assertEquals(listOf("text", "image", "audio", "video"), modalities(InputModes(image = true, audio = true)))
        assertEquals(listOf("text", "image", "video"), modalities(InputModes(image = true)))
        assertEquals(listOf("text", "audio"), modalities(InputModes(audio = true)))
        assertEquals(listOf("text"), modalities(InputModes()))
        // a chat model never lists video
        assertEquals(listOf("text", "image", "audio"), InputModality.of(text = true, image = true, audio = true))
    }

    @Test
    fun anEmbeddingEntryOfUnknownLengthOmitsDimensions() {
        val json = com.google.gson.JsonParser.parseString(Gson().toJson(ModelInfo.fromEmbedding("e", 1L, "CPU", InputModes(), null))).asJsonObject
        assertFalse(json.has("dimensions"))
        assertFalse(json.has("supported_dimensions"))
    }

    @Test
    fun supportedDimensionsStartWithTheFullLengthAndKeepOnlyShorterOnes() {
        assertEquals(listOf(768, 512, 256, 128), EmbeddingDimensions.supported(768))
        assertEquals(listOf(384, 256, 128), EmbeddingDimensions.supported(384))
        assertEquals(listOf(100), EmbeddingDimensions.supported(100))
        assertEquals(listOf(512, 256, 128), EmbeddingDimensions.supported(512))
    }

    @Test
    fun theListOrdersChatModelsFirstThenEmbeddingModelsEachById() {
        val chatB = ModelInfo(id = "b", created = 1L)
        val chatA = ModelInfo(id = "a", created = 1L)
        val embedA = ModelInfo.fromEmbedding("a-embed", 1L, "CPU", InputModes(), 4)
        val embedZ = ModelInfo.fromEmbedding("0-embed", 1L, "CPU", InputModes(), 4)
        assertEquals(listOf("a", "b", "0-embed", "a-embed"), ModelInfo.inListOrder(listOf(embedA, chatB, embedZ, chatA)).map { it.id })
    }

    @Test
    fun theNotFoundAndUnknownUrlErrorsHaveTheDocumentedShape() {
        val gone = ErrorDetail.modelNotFound("nope")
        assertEquals(ErrorDetail("The model 'nope' does not exist", "invalid_request_error", "model_not_found", "model"), gone)
        val unknown = ErrorDetail.unknownUrl("POST", "/v1/models")
        assertEquals(ErrorDetail("Unknown request URL: POST /v1/models", "invalid_request_error", "unknown_url", null), unknown)
    }

    @Test
    fun anEmbeddingResponseSerialisesInOpenAisKeyOrderWithZeroUsage() {
        val response = EmbeddingResponse(
            data = listOf(EmbeddingData(index = 0, embedding = floatArrayOf(0.5f, -1f)), EmbeddingData(index = 1, embedding = "AACAPw==")),
            model = "m"
        )
        assertEquals(
            """{"object":"list","data":[{"object":"embedding","index":0,"embedding":[0.5,-1.0]},{"object":"embedding","index":1,"embedding":"AACAPw=="}],"model":"m","usage":{"prompt_tokens":0,"total_tokens":0}}""",
            OpenAIServer.embeddingGson.toJson(response.toJsonTree())
        )
    }

    @Test
    fun anEmbeddingRequestKeepsEveryFieldAsJsonAndIgnoresUnknownOnes() {
        val request = Gson().fromJson("""{"model":"m","input":["a"],"encoding_format":"base64","dimensions":256,"user":"u","other":1}""", EmbeddingRequest::class.java)
        assertEquals("m", request.modelId)
        assertTrue(request.input!!.isJsonArray)
        assertEquals("base64", request.encoding_format!!.asString)
        assertEquals(256, request.dimensions!!.asInt)
    }
}
