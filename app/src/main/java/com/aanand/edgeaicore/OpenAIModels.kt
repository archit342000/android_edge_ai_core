package com.aanand.edgeaicore

import com.google.gson.JsonElement
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter

data class ChatCompletionRequest(
    val model: String? = null,
    val messages: List<ChatMessage>,
    val temperature: Double? = null,
    val top_p: Double? = null,
    val top_k: Int? = null,
    val stream: Boolean? = false,
    val stream_options: StreamOptions? = null,
    val max_tokens: Int? = null,
    val max_completion_tokens: Int? = null,
    val presence_penalty: Double? = null,
    val frequency_penalty: Double? = null,
    val seed: Int? = null,
    val tools: List<ToolDto>? = null,
    val tool_choice: JsonElement? = null,
    val response_format: ResponseFormatDto? = null,
    val reasoning_effort: String? = null,
    /** Only 1 is supported (one serial engine); another value is a 400. */
    val n: Int? = null,
    /** A string or a list of strings that end the answer; validated by [ChatRequestValidator]. */
    val stop: JsonElement? = null
) {
    /** The output cap: `max_completion_tokens` (OpenAI's newer name) wins over `max_tokens`. */
    val maxOutputTokens: Int? get() = max_completion_tokens ?: max_tokens
}

/** The `stream_options` request field; only `include_usage` is supported. */
data class StreamOptions(
    val include_usage: Boolean? = null
)

/**
 * One chat message. `content` is null for an assistant turn that only carries `tool_calls`; a `tool` message answers
 * the call with the same `tool_call_id`.
 */
data class ChatMessage(
    val role: String,
    val content: JsonElement? = null,
    val tool_calls: List<ToolCallDto>? = null,
    val tool_call_id: String? = null,
    val name: String? = null
)

/** An OpenAI tool call; `index` is only set in streaming chunks. */
data class ToolCallDto(
    val index: Int? = null,
    val id: String? = null,
    val type: String? = "function",
    val function: FunctionCallDto? = null
)

/** `arguments` is a JSON object encoded as a string, as OpenAI sends it. */
data class FunctionCallDto(val name: String? = null, val arguments: String? = null)

/** A tool the client offers: only `type: "function"` exists. */
data class ToolDto(val type: String? = "function", val function: ToolFunctionDto? = null)

data class ToolFunctionDto(val name: String? = null, val description: String? = null, val parameters: JsonElement? = null)

/** `type` is `text`, `json_object` or `json_schema`. */
data class ResponseFormatDto(val type: String? = null, val json_schema: JsonSchemaDto? = null)

data class JsonSchemaDto(val name: String? = null, val schema: JsonElement? = null)

data class ChatCompletionResponse(
    val id: String,
    val `object`: String = "chat.completion",
    val created: Long,
    val model: String,
    val choices: List<Choice>,
    val usage: Usage
)

data class Choice(
    val index: Int,
    val message: ChatMessageResponse,
    val finish_reason: String
)

data class ChatMessageResponse(
    val role: String,
    val content: String?,
    val tool_calls: List<ToolCallDto>? = null,
    val reasoning_content: String? = null
)

data class Usage(
    val prompt_tokens: Int,
    val completion_tokens: Int,
    val total_tokens: Int,
    val prompt_tokens_details: PromptTokensDetails? = null
)

data class PromptTokensDetails(
    val cached_tokens: Int? = null
)

/**
 * Token counts of one generation, as the official LiteRT-LM server computes them: [completionTokens] is the number of
 * decoded tokens, [promptTokens] is the prefilled tokens plus the [cachedTokens] already in the KV cache.
 */
data class TokenUsage(
    val promptTokens: Int,
    val completionTokens: Int,
    val cachedTokens: Int
) {
    val totalTokens: Int get() = promptTokens + completionTokens

    fun toUsage() = Usage(
        prompt_tokens = promptTokens,
        completion_tokens = completionTokens,
        total_tokens = totalTokens,
        prompt_tokens_details = PromptTokensDetails(cached_tokens = cachedTokens)
    )

    companion object {
        /**
         * @param prefillTokens tokens prefilled for this generation (`BenchmarkInfo.lastPrefillTokenCount`)
         * @param decodeTokens tokens decoded (`BenchmarkInfo.lastDecodeTokenCount`)
         * @param kvTokenCount tokens now in the conversation's KV cache (`Conversation.getTokenCount()`)
         */
        fun from(prefillTokens: Int, decodeTokens: Int, kvTokenCount: Int): TokenUsage {
            val cached = maxOf(0, kvTokenCount - prefillTokens - decodeTokens)
            return TokenUsage(promptTokens = cached + prefillTokens, completionTokens = decodeTokens, cachedTokens = cached)
        }
    }
}

/** The engine finished a generation but its token counts could not be read. */
class UsageUnavailableException(cause: Throwable) : Exception(MESSAGE, cause) {
    companion object {
        /** The only text a client sees for this failure; never the cause's message. */
        const val MESSAGE = "Token usage unavailable"
    }
}

// ===========================
// Conversation Management Models
// ===========================

/**
 * Response for conversation creation
 */
data class ConversationResponse(
    val conversation_id: String,
    val ttl_ms: Long,
    val created_at: Long,
    val expires_at: Long
)

/**
 * Response for conversation info query
 */
data class ConversationInfoResponse(
    val conversation_id: String,
    val ttl_ms: Long,
    val created_at: Long,
    val last_access_time: Long,
    val expires_at: Long,
    val remaining_ttl_ms: Long
)

/**
 * Generic success response
 */
data class SuccessResponse(
    val success: Boolean
)

/**
 * Body of the health routes: the server answers while at least one model is ready. It names no backend (4.0.0: the backend
 * of each model is in its `/v1/models` entry).
 */
data class HealthResponse(
    val status: String
)

/**
 * Body of `/v1/load`: [load] is the number of requests held across all models, [models] the number held for each ready model
 * (id to count, in registry order; a ready model with nothing held reads 0).
 */
data class LoadResponse(
    val load: Int,
    val models: Map<String, Int>
)

/**
 * Error body of every route and every SSE error event: OpenAI's `{"error":{"message","type","code","param"}}`.
 */
data class ErrorResponse(
    val error: ErrorDetail
)

/**
 * One error as a client sees it. [message] is always a fixed, client-safe text (never an exception's own text);
 * [type] and [code] are stable strings clients may branch on. [param] names the offending request field; it is
 * always `null` today but always serialised (see [ErrorDetailAdapter]).
 *
 * The companion object is the catalogue of every Edge error: routes reference these entries and never build their own.
 */
data class ErrorDetail(
    val message: String,
    val type: String,
    val code: String,
    val param: String? = null
) {
    companion object {
        const val TYPE_INVALID_REQUEST = "invalid_request_error"
        const val TYPE_AUTHENTICATION = "authentication_error"
        const val TYPE_SERVER = "server_error"

        const val CODE_INVALID_API_KEY = "invalid_api_key"
        const val CODE_INVALID_REQUEST_BODY = "invalid_request_body"
        const val CODE_INVALID_REQUEST = "invalid_request"
        const val CODE_UNSUPPORTED_INPUT = "unsupported_input"
        const val CODE_BAD_REQUEST = "bad_request"
        const val CODE_MODEL_NOT_LOADED = "model_not_loaded"
        const val CODE_MODEL_NOT_FOUND = "model_not_found"

        /** The `param` of an error about the request's `model` field. */
        const val PARAM_MODEL = "model"
        const val CODE_SERVER_BUSY = "server_busy"
        const val CODE_GENERATION_TIMEOUT = "generation_timeout"
        const val CODE_INFERENCE_FAILED = "inference_failed"
        const val CODE_USAGE_UNAVAILABLE = "usage_unavailable"
        const val CODE_EMPTY_RESPONSE = "empty_response"
        const val CODE_UNKNOWN_URL = "unknown_url"

        /** 401: the bearer token is missing or wrong. */
        val INVALID_API_KEY = ErrorDetail("Invalid or missing API key", TYPE_AUTHENTICATION, CODE_INVALID_API_KEY)

        /** 400: the body could not be read as JSON of the expected shape. */
        val INVALID_REQUEST_BODY = ErrorDetail("Invalid request body", TYPE_INVALID_REQUEST, CODE_INVALID_REQUEST_BODY)

        /** 400: a request without a non-system message. */
        val NO_USER_MESSAGE = ErrorDetail("messages must include a non-system message", TYPE_INVALID_REQUEST, CODE_INVALID_REQUEST)

        /** 400: an image part for a model without an image encoder. */
        val IMAGE_UNSUPPORTED = ErrorDetail("Model does not support image input", TYPE_INVALID_REQUEST, CODE_UNSUPPORTED_INPUT)

        /** 400: an audio part for a model without an audio encoder. */
        val AUDIO_UNSUPPORTED = ErrorDetail("Model does not support audio input", TYPE_INVALID_REQUEST, CODE_UNSUPPORTED_INPUT)

        /** 400: a video part for an embedding model without image input (a video is read as frames, which are images). */
        val VIDEO_UNSUPPORTED = ErrorDetail("Model does not support video input", TYPE_INVALID_REQUEST, CODE_UNSUPPORTED_INPUT)

        /** 400: a video data URL of a type other than `video/mp4`. */
        val VIDEO_NOT_MP4 = ErrorDetail("Video must be an MP4", TYPE_INVALID_REQUEST, CODE_UNSUPPORTED_INPUT)

        /** 400: the bytes are not an MP4 the phone can decode. */
        val VIDEO_UNDECODABLE = ErrorDetail(VideoUnsupportedException.MESSAGE, TYPE_INVALID_REQUEST, CODE_UNSUPPORTED_INPUT)

        /** 400: any other unexpected failure outside generation. */
        val BAD_REQUEST = ErrorDetail("Bad request", TYPE_INVALID_REQUEST, CODE_BAD_REQUEST)

        /** 503 (chat with `param` `"model"`, health, load): the model is not loaded. */
        val MODEL_NOT_LOADED = ErrorDetail(ModelNotLoadedException.MESSAGE, TYPE_SERVER, CODE_MODEL_NOT_LOADED)

        /** 400: a request that names no model (missing or empty `model`). */
        val MODEL_REQUIRED = ErrorDetail("model is required", TYPE_INVALID_REQUEST, CODE_INVALID_REQUEST, PARAM_MODEL)

        /**
         * 404: the `model` names no model. This entry is the form without an id; a route sends [modelNotFound], which
         * names the id the client sent.
         */
        val MODEL_NOT_FOUND = ErrorDetail("The model does not exist", TYPE_INVALID_REQUEST, CODE_MODEL_NOT_FOUND, PARAM_MODEL)

        /** 404: [MODEL_NOT_FOUND] with the id the client sent (not a secret): a chat or embeddings request, or `GET /v1/models/{id}`. */
        fun modelNotFound(id: String) = MODEL_NOT_FOUND.copy(message = "The model '$id' does not exist")

        /** 400: the model [id] is of a kind the endpoint does not serve (an embedding model on chat, a chat model on embeddings). */
        fun modelWrongKind(id: String) =
            ErrorDetail("The model '$id' does not support this endpoint", TYPE_INVALID_REQUEST, CODE_INVALID_REQUEST, PARAM_MODEL)

        /** 503 (with `Retry-After`) or an SSE event: too many requests held, or the queue wait ran out. */
        val SERVER_BUSY = ErrorDetail(EngineBusyException.MESSAGE, TYPE_SERVER, CODE_SERVER_BUSY)

        /** 504 or an SSE event: a generation ran past its limit. */
        val GENERATION_TIMEOUT = ErrorDetail(GenerationTimeoutException.MESSAGE, TYPE_SERVER, CODE_GENERATION_TIMEOUT)

        /** 500 or an SSE event: the engine failed. */
        val INFERENCE_FAILED = ErrorDetail("Inference failed", TYPE_SERVER, CODE_INFERENCE_FAILED)

        /** 500: the reply finished but its token counts could not be read. */
        val USAGE_UNAVAILABLE = ErrorDetail(UsageUnavailableException.MESSAGE, TYPE_SERVER, CODE_USAGE_UNAVAILABLE)

        /** 500: the engine returned no reply. */
        val EMPTY_RESPONSE = ErrorDetail("Empty response from model", TYPE_SERVER, CODE_EMPTY_RESPONSE)

        /** 404: no route answers this [method] and [path] (an unknown path, or a known one with another method). */
        fun unknownUrl(method: String, path: String) =
            ErrorDetail("Unknown request URL: $method $path", TYPE_INVALID_REQUEST, CODE_UNKNOWN_URL)

        /** 400: a request field is invalid; [message] is a fixed validator text, never user input. */
        fun invalidRequest(message: String) = ErrorDetail(message, TYPE_INVALID_REQUEST, CODE_INVALID_REQUEST)

        /**
         * The error a client may see for [error]: the catalogue entry of a known exception, otherwise [fallback].
         * Never an exception's own text, which can name internal classes, paths or echo the input; the detail goes to the log.
         */
        fun of(error: Throwable, fallback: ErrorDetail): ErrorDetail = when (error) {
            is EngineBusyException -> SERVER_BUSY
            is GenerationTimeoutException -> GENERATION_TIMEOUT
            is UsageUnavailableException -> USAGE_UNAVAILABLE
            is ModelNotLoadedException -> MODEL_NOT_LOADED
            else -> fallback
        }
    }
}

/**
 * Writes an [ErrorDetail] with its four fields in a fixed order and `param` as JSON null (Gson would drop it).
 * Registered per type, so every other body keeps omitting null fields.
 */
class ErrorDetailAdapter : TypeAdapter<ErrorDetail>() {
    override fun write(out: JsonWriter, value: ErrorDetail?) {
        if (value == null) {
            out.nullValue()
            return
        }
        val previous = out.serializeNulls
        out.serializeNulls = true
        try {
            out.beginObject()
            out.name("message").value(value.message)
            out.name("type").value(value.type)
            out.name("code").value(value.code)
            out.name("param").value(value.param)
            out.endObject()
        } finally {
            out.serializeNulls = previous
        }
    }

    override fun read(reader: JsonReader): ErrorDetail? {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return null
        }
        var message = ""
        var type = ""
        var code = ""
        var param: String? = null
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "message" -> message = reader.nextString()
                "type" -> type = reader.nextString()
                "code" -> code = reader.nextString()
                "param" -> if (reader.peek() == JsonToken.NULL) reader.nextNull() else param = reader.nextString()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return ErrorDetail(message, type, code, param)
    }
}

/** The body of `GET /v1/models`. */
data class ModelListResponse(
    val `object`: String = "list",
    val data: List<ModelInfo>
)

/** What a model accepts as input, as `input_modalities` names it. */
object InputModality {
    const val TEXT = "text"
    const val IMAGE = "image"
    const val AUDIO = "audio"

    /** An embedding model with image input also takes video (the app reads it as frames). */
    const val VIDEO = "video"

    fun of(text: Boolean, image: Boolean, audio: Boolean, video: Boolean = false): List<String> =
        listOfNotNull(TEXT.takeIf { text }, IMAGE.takeIf { image }, AUDIO.takeIf { audio }, VIDEO.takeIf { video })
}

/** The `kind` of a model entry. */
object ModelKindName {
    const val CHAT = "chat"
    const val EMBEDDING = "embedding"
}

/** The vector lengths an embedding model can be asked for (`supported_dimensions`). */
object EmbeddingDimensions {
    /** Shorter lengths the engine can cut a vector to (Matryoshka-trained models keep their quality there). */
    private val SHORTER = listOf(512, 256, 128)

    /** The full length first, then each shorter length below it, largest first. */
    fun supported(full: Int): List<Int> = listOf(full) + SHORTER.filter { it < full }
}

/**
 * One entry of the model list. The null fields are omitted from the JSON: a chat entry has the context and capability
 * fields, an embedding entry has `dimensions` and `supported_dimensions`.
 */
data class ModelInfo(
    val id: String,
    val `object`: String = "model",
    /** When the model was loaded, in epoch seconds; the same on every call until another model loads. */
    val created: Long,
    val owned_by: String = "user",
    /** `chat` or `embedding` ([ModelKindName]). */
    val kind: String = ModelKindName.CHAT,
    /** What the model accepts: `text`, `image`, `audio`, `video` ([InputModality]). */
    val input_modalities: List<String> = listOf(InputModality.TEXT),
    /** The backend in use (`CPU`, `GPU` or `NPU`); omitted when unknown. */
    val backend: String? = null,
    /** The effective context in tokens (the clamped request, else the declared maximum); omitted when unknown. */
    val context_length: Int? = null,
    /** The maximum context the model file declares; omitted when it declares none. */
    val max_context_length: Int? = null,
    /** True when the context size is dynamic, so [max_context_length] is not a hard limit; null for an embedding model. */
    val dynamic_context: Boolean? = false,
    /** Null for an embedding model. */
    val capabilities: ModelCapabilityFlags? = ModelCapabilityFlags(),
    /** The full vector length of an embedding model; omitted when unknown. */
    val dimensions: Int? = null,
    /** The vector lengths an embedding model can be asked for; omitted when [dimensions] is unknown. */
    val supported_dimensions: List<Int>? = null
) {
    companion object {
        /** Chat models first, then embedding models, each by id. */
        fun inListOrder(models: List<ModelInfo>): List<ModelInfo> =
            models.sortedWith(compareBy<ModelInfo> { it.kind != ModelKindName.CHAT }.thenBy { it.id })

        fun from(model: LoadedModel, backend: String? = null) = ModelInfo(
            id = model.id,
            created = model.createdSeconds,
            input_modalities = InputModality.of(text = true, image = model.vision, audio = model.audio),
            backend = backend,
            context_length = model.contextLength,
            max_context_length = LoadedModel.declaredMaxOf(model.capabilities),
            dynamic_context = model.capabilities.dynamicContext,
            capabilities = ModelCapabilityFlags(
                vision = model.vision,
                audio = model.audio,
                tools = model.capabilities.supportsTools,
                thinking = model.capabilities.supportsThinking
            )
        )

        fun fromEmbedding(id: String, createdSeconds: Long, backend: String?, inputs: InputModes, dimension: Int?) = ModelInfo(
            id = id,
            created = createdSeconds,
            kind = ModelKindName.EMBEDDING,
            input_modalities = InputModality.of(inputs.text, inputs.image, inputs.audio, video = inputs.image),
            backend = backend,
            context_length = null,
            max_context_length = null,
            dynamic_context = null,
            capabilities = null,
            dimensions = dimension,
            supported_dimensions = dimension?.let(EmbeddingDimensions::supported)
        )
    }
}

/**
 * What a client can rely on: `vision` and `audio` mean a usable encoder exists; `tools` and `thinking` are the model's
 * metadata (informational).
 */
data class ModelCapabilityFlags(
    val vision: Boolean = false,
    val audio: Boolean = false,
    val tools: Boolean = false,
    val thinking: Boolean = false
)

/** The `finish_reason` of a completed reply. */
object FinishReason {
    const val STOP = "stop"
    const val LENGTH = "length"
    const val TOOL_CALLS = "tool_calls"

    /** `tool_calls` wins; `length` when the output cap was reached; otherwise `stop`. */
    fun of(hasToolCalls: Boolean, completionTokens: Int, maxOutputTokens: Int?, stoppedBySequence: Boolean = false): String = when {
        hasToolCalls -> TOOL_CALLS
        stoppedBySequence -> STOP
        maxOutputTokens != null && completionTokens >= maxOutputTokens -> LENGTH
        else -> STOP
    }
}

/**
 * The body of `POST /v1/embeddings`. Every field is read leniently (a [JsonElement]) so [EmbeddingRequestValidator] can
 * refuse a wrong type with a fixed message instead of a parse failure; unknown fields are ignored.
 */
data class EmbeddingRequest(
    /** A JSON string for a valid request; kept as a [JsonElement] so a number or object is refused as an unreadable body. */
    val model: JsonElement? = null,
    val input: JsonElement? = null,
    val encoding_format: JsonElement? = null,
    val dimensions: JsonElement? = null,
    /** Accepted and ignored. */
    val user: JsonElement? = null
) {
    /** The `model` string; null when absent or JSON null. A non-string was already refused when the body was read. */
    val modelId: String? get() = model?.takeIf { it.isJsonPrimitive }?.asString
}

/** The body of a `200` from `POST /v1/embeddings`. */
data class EmbeddingResponse(
    val `object`: String = "list",
    val data: List<EmbeddingData>,
    val model: String,
    val usage: EmbeddingUsage = EmbeddingUsage()
) {
    /**
     * The JSON tree with the keys in the documented order. Gson would write a class's fields in whatever order the
     * runtime lists them, and ART does not list them in declaration order (a device answered `data` first), so the
     * order is fixed here for every runtime. A float list holds the values as numbers; the caller refuses a
     * non-finite value first, which JSON cannot carry.
     */
    fun toJsonTree(): com.google.gson.JsonObject = com.google.gson.JsonObject().apply {
        addProperty("object", `object`)
        add("data", com.google.gson.JsonArray().also { array ->
            data.forEach { item ->
                array.add(com.google.gson.JsonObject().apply {
                    addProperty("object", item.`object`)
                    addProperty("index", item.index)
                    val vector = item.embedding
                    if (vector is FloatArray) {
                        add("embedding", com.google.gson.JsonArray(vector.size).also { numbers -> vector.forEach { numbers.add(it) } })
                    } else {
                        addProperty("embedding", vector as String)
                    }
                })
            }
        })
        addProperty("model", model)
        add("usage", com.google.gson.JsonObject().apply {
            addProperty("prompt_tokens", usage.prompt_tokens)
            addProperty("total_tokens", usage.total_tokens)
        })
    }
}

/** One vector: [embedding] is a list of numbers, or a base64 string of packed little-endian float32 values. */
data class EmbeddingData(
    val `object`: String = "embedding",
    val index: Int,
    val embedding: Any
)

/** LiteRT-LM reports no token count for an embedding call, so both counts are 0. */
data class EmbeddingUsage(
    val prompt_tokens: Int = 0,
    val total_tokens: Int = 0
)
