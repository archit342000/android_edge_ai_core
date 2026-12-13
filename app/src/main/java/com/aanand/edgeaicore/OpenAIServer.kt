package com.aanand.edgeaicore

import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.ContentType
import io.ktor.http.URLDecodeException
import io.ktor.http.decodeURLPart
import io.ktor.serialization.gson.gson
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.channels.Channel
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class OpenAIServer(
    /**
     * The chat model a request is served by, read once at the start of each request. Until requests choose their model, this
     * is the one-model API: the service gives the first ready chat model, and a manager with nothing loaded when there is none.
     */
    private val chatSource: () -> AiEngineManager,
    /** Chooses the model of a chat or embeddings request from its `model` field. By default the one chat model [chatSource] gives. */
    private val router: ModelRouter = ModelRouter.single(chatSource),
    /** Calls the callback when the call's client goes away; null = not watched. A seam so tests can simulate a disconnect. */
    private val onClientGone: (ApplicationCall, () -> Unit) -> DisposableHandle? = NettyDisconnect::watch,
    /**
     * The models `GET /v1/models` lists and `GET /v1/models/{id}` retrieves: the ready ones, read once per request. By default
     * the one chat model [chatSource] gives, when it is loaded.
     */
    private val modelsSource: () -> List<ModelInfo> = {
        val manager = chatSource()
        listOfNotNull(manager.loadedModel?.let { ModelInfo.from(it, manager.activeBackend) })
    },
    /**
     * The ids of the models that are ready (chat and embedding): what `/health` and `/v1/load` describe. By default the ids of
     * [modelsSource], the same list `GET /v1/models` shows.
     */
    private val readyModels: () -> List<String> = { modelsSource().map { it.id } },
    private val isValidToken: (String?) -> Boolean
) {
    /** A server over one fixed chat model. */
    constructor(
        aiEngineManager: AiEngineManager,
        onClientGone: (ApplicationCall, () -> Unit) -> DisposableHandle? = NettyDisconnect::watch,
        isValidToken: (String?) -> Boolean
    ) : this({ aiEngineManager }, ModelRouter.single(aiEngineManager), onClientGone, isValidToken = isValidToken)

    /** Chat requests held at once (one running, the rest waiting); more are refused at once. Tests shorten these. */
    @Volatile internal var maxActiveRequests: Int = MAX_ACTIVE_CHAT_REQUESTS
    @Volatile internal var queueWaitMs: Long = QUEUE_WAIT_MS
    @Volatile internal var generationTimeoutMs: Long = GENERATION_TIMEOUT_MS

    private var server: NettyApplicationEngine? = null
    private val activeRequests = AtomicInteger(0)

    /** The requests held for each model, chat and embeddings (by the id of the model that serves them); the totals are [activeRequests] (chat) and [activeEmbeddings]. */
    private val heldByModel = ConcurrentHashMap<String, AtomicInteger>()

    /** The embeddings requests held now, across models (they are counted for their model in [heldByModel] too, and not toward the chat cap). */
    private val activeEmbeddings = AtomicInteger(0)

    /**
     * Starts the listener: on 127.0.0.1 unless [allowNetwork] is set, then on every interface. A caller that forgets the
     * argument gets loopback. A start while a listener is running keeps that listener: [stop] first to change the mode. [port] is for tests that bind an ephemeral port. A failed start leaves no half-created engine,
     * so a retry creates a fresh one.
     */
    fun start(allowNetwork: Boolean = false, port: Int = PORT) {
        if (server != null) return
        val host = hostFor(allowNetwork)
        Log.i(TAG, "Starting OpenAI Server on $host:$port (${if (allowNetwork) "network allowed" else "loopback only"})")

        // Netty closes a response that has written nothing for 10 s by default; a stream whose first token comes after a long prefill (an
        // audio or image prompt on a CPU) is not idle, so the bound is raised above the 10 minute generation limit. A client that leaves is
        // noticed through its closed connection; one that stays and stops reading is cut after this bound.
        val engine = embeddedServer(Netty, port = port, host = host, configure = { responseWriteTimeoutSeconds = RESPONSE_WRITE_TIMEOUT_SECONDS }) {
            module()
        }
        try {
            engine.start(wait = false)
        } catch (e: Throwable) {
            runCatching { engine.stop(0, 0) }
                .onFailure { Log.w(TAG, "Could not stop the half-started server", it) }
            throw e
        }
        server = engine
    }

    /** The host and port the listener is really bound to, or null when stopped. For tests. */
    internal fun boundAddress(): Pair<String, Int>? {
        val connector = runBlocking { server?.resolvedConnectors()?.firstOrNull() } ?: return null
        return connector.host to connector.port
    }

    fun stop() {
        Log.i(TAG, "Stopping OpenAI Server...")
        server?.stop(1000, 2000)
        server = null
    }

    /** Installs JSON serialisation and the routes. Used by [start] and by route tests. */
    internal fun Application.module() {
        install(ContentNegotiation) {
            gson {
                registerTypeAdapter(ErrorDetail::class.java, ErrorDetailAdapter())
                setPrettyPrinting()
            }
        }
        configureRouting()
    }

    private fun Application.configureRouting() {
        routing {
            route("/$V1") {
                // Chat Completions
                post("/chat/completions") {
                    val token = extractToken(call.request.header("Authorization"))
                    if (!isValidToken(token)) {
                        call.respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorDetail.INVALID_API_KEY))
                        return@post
                    }

                    val held = activeRequests.incrementAndGet()
                    // The model that serves the request is known once the route resolves it; it is then counted for that model too.
                    var servedModelId: String? = null
                    try {
                        if (held > maxActiveRequests) {
                            Log.w(TAG, "Refusing a chat request: $held requests held")
                            call.response.headers.append(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                            call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(ErrorDetail.SERVER_BUSY))
                            return@post
                        }
                        val request = receiveChatRequest(call)
                        // The model comes first, before the stream starts: every refusal is a real HTTP error.
                        val route = router.resolveChat(request.model)
                        if (route is ModelRouter.Route.Refused) {
                            if (route.retryAfter) call.response.headers.append(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                            call.respond(route.status, ErrorResponse(route.error))
                            return@post
                        }
                        val chat = route as ModelRouter.Route.Chat
                        val aiEngineManager = chat.manager
                        val modelId = chat.entry.id
                        servedModelId = modelId
                        heldByModel.getOrPut(modelId) { AtomicInteger(0) }.incrementAndGet()
                        // Media input needs an encoder; a model without one gets a fixed 400 instead of a native failure
                        val encoders = aiEngineManager.activeEncoders
                        val unsupportedInput = when {
                            aiEngineManager.isModelLoaded && MessageParts.hasImage(request.messages) && !encoders.supportsImages -> ErrorDetail.IMAGE_UNSUPPORTED
                            aiEngineManager.isModelLoaded && MessageParts.hasAudio(request.messages) && !encoders.supportsAudio -> ErrorDetail.AUDIO_UNSUPPORTED
                            else -> null
                        }
                        if (unsupportedInput != null) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(unsupportedInput))
                            return@post
                        }
                        val validationError = ChatRequestValidator.validate(request)
                        if (validationError != null) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(ErrorDetail.invalidRequest(validationError)))
                            return@post
                        }
                        // Tools, response format, reasoning effort and tool messages: invalid input is a fixed 400
                        val chatOptions = try {
                            OpenAIToolMapper.prepare(request)
                        } catch (e: IllegalArgumentException) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(ErrorDetail.invalidRequest(e.message ?: "Invalid request")))
                            return@post
                        }
                        val options = GenerationOptions(
                            maxOutputTokens = request.maxOutputTokens,
                            presencePenalty = request.presence_penalty?.toFloat(),
                            frequencyPenalty = request.frequency_penalty?.toFloat()
                        )
                        val conversationId = UUID.randomUUID().toString()

                        // System messages become the system instruction; the rest are the conversation turns.
                        val (systemInstruction, turns) = SystemPromptSplitter.split(request.messages)
                        if (turns.isEmpty()) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(ErrorDetail.NO_USER_MESSAGE))
                            return@post
                        }

                        // Create transient state for this request
                        val state = ConversationState(
                            conversationId = conversationId,
                            apiToken = token!!,
                            ttlMs = 0, // Transient
                            systemInstruction = systemInstruction,
                            temperature = request.temperature ?: 0.8,
                            topP = request.top_p ?: 0.95,
                            topK = request.top_k ?: 40,
                            seed = request.seed ?: 0
                        )

                        if (request.stream == true) {
                            try {
                                call.respondTextWriter(contentType = ContentType.Text.EventStream) {
                                    val channel = Channel<String>(Channel.UNLIMITED)
                                    // Updated from the engine's callback thread, read when the reply completes
                                    val streamedToolCalls = java.util.concurrent.atomic.AtomicInteger()
                                    val gson = GsonBuilder().create()
                                    fun sendDelta(delta: ChunkDelta, finishReason: String? = null) {
                                        val chunk = ChatCompletionChunk(
                                            id = "chatcmpl-${UUID.randomUUID()}",
                                            created = System.currentTimeMillis() / 1000,
                                            model = modelId,
                                            choices = listOf(ChunkChoice(index = 0, delta = delta, finish_reason = finishReason))
                                        )
                                        channel.trySend("data: ${gson.toJson(chunk)}\n\n")
                                    }

                                    // The generation job is a child of this call: a failed write cancels it, which
                                    // cancels native decoding (AiEngineManager) and frees the inference lock.
                                    coroutineScope {
                                        val job = launch(Dispatchers.IO) {
                                            try {
                                                aiEngineManager.generateConversationResponseAsync(
                                                    state = state,
                                                    messages = turns,
                                                    chatOptions = chatOptions,
                                                    queueWaitMs = queueWaitMs,
                                                    generationTimeoutMs = generationTimeoutMs,
                                                    onReasoning = { sendDelta(ChunkDelta(reasoning_content = it)) },
                                                    onToolCalls = { calls ->
                                                        val mapped = OpenAIToolMapper.toOpenAiToolCalls(calls)
                                                            .map { it.copy(index = streamedToolCalls.getAndIncrement()) }
                                                        sendDelta(ChunkDelta(tool_calls = mapped))
                                                    },
                                                    onToken = { token -> sendDelta(ChunkDelta(content = token)) },
                                                    onComplete = { _, usage, stopped ->
                                                        sendDelta(ChunkDelta(), FinishReason.of(streamedToolCalls.get() > 0, usage.completionTokens, request.maxOutputTokens, stopped))
                                                        if (request.stream_options?.include_usage == true) {
                                                            val usageChunk = ChatCompletionChunk(
                                                                id = "chatcmpl-${UUID.randomUUID()}",
                                                                created = System.currentTimeMillis() / 1000,
                                                                model = modelId,
                                                                choices = emptyList(),
                                                                usage = usage.toUsage()
                                                            )
                                                            channel.trySend("data: ${GsonBuilder().create().toJson(usageChunk)}\n\n")
                                                        }
                                                        channel.trySend("data: [DONE]\n\n")
                                                        channel.close()
                                                    },
                                                    onErrorCallback = { error ->
                                                        // A cancel is a client disconnect, not an error to send.
                                                        if (error !is CancellationException) {
                                                            Log.e(TAG, "Streaming error", error)
                                                            val errorJson = errorGson.toJson(ErrorResponse(clientError(error, ErrorDetail.INFERENCE_FAILED)))
                                                            channel.trySend("data: $errorJson\n\n")
                                                        }
                                                        channel.close()
                                                    },
                                                    options = options
                                                )
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                Log.e(TAG, "Streaming launch error", e)
                                                val errorJson = errorGson.toJson(ErrorResponse(clientError(e, ErrorDetail.INFERENCE_FAILED)))
                                                channel.trySend("data: $errorJson\n\n")
                                                channel.close()
                                            }
                                        }

                                        // A client that leaves before the first token (queued or in prefill) is noticed
                                        // through the closed connection, not only through a failed write.
                                        val watcher = onClientGone(call) { stopForGoneClient(channel, job) }
                                        try {
                                            // Write to the response stream
                                            OpenAIServer.forwardChunks(channel, job) { msg ->
                                                write(msg)
                                                flush()
                                            }
                                        } finally {
                                            watcher?.dispose()
                                        }
                                    }
                                }
                            } catch (e: IOException) {
                                // The connection failed; a failed write is already handled (and logged) by forwardChunks.
                                Log.d(TAG, "Streaming response closed after an I/O error")
                            }
                        } else {
                            var finalResponse: String? = null
                            var finalUsage: TokenUsage? = null
                            var finalStopped = false
                            var errorOccurred: Throwable? = null
                            val reasoning = StringBuilder()
                            val toolCalls = mutableListOf<com.google.ai.edge.litertlm.ToolCall>()

                            // The generation is a child job so a client disconnect can cancel it (and with it native decoding).
                            val clientGone = java.util.concurrent.atomic.AtomicBoolean(false)
                            coroutineScope {
                                val generation = launch(Dispatchers.IO) {
                                    aiEngineManager.generateConversationResponseAsync(
                                        state = state,
                                        messages = turns,
                                        onToken = { /* No-op for non-streaming */ },
                                        onComplete = { text, usage, stopped -> finalResponse = text; finalUsage = usage; finalStopped = stopped },
                                        onErrorCallback = { errorOccurred = it },
                                        options = options,
                                        chatOptions = chatOptions,
                                        queueWaitMs = queueWaitMs,
                                        generationTimeoutMs = generationTimeoutMs,
                                        onReasoning = { reasoning.append(it) },
                                        onToolCalls = { toolCalls.addAll(it) }
                                    )
                                }
                                val watcher = onClientGone(call) {
                                    clientGone.set(true)
                                    generation.cancel()
                                }
                                try {
                                    generation.join()
                                } finally {
                                    watcher?.dispose()
                                }
                            }
                            if (clientGone.get()) {
                                Log.i(TAG, CLIENT_GONE_LOG)
                                return@post
                            }

                            if (errorOccurred is EngineBusyException) {
                                call.response.headers.append(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                                call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(ErrorDetail.SERVER_BUSY))
                                return@post
                            }
                            if (errorOccurred is ModelNotLoadedException) {
                                // The model was unloaded between the route and the engine call.
                                call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(ErrorDetail.MODEL_NOT_LOADED.copy(param = ErrorDetail.PARAM_MODEL)))
                                return@post
                            }
                            if (errorOccurred is GenerationTimeoutException) {
                                call.respond(HttpStatusCode.GatewayTimeout, ErrorResponse(ErrorDetail.GENERATION_TIMEOUT))
                                return@post
                            }
                            val error = errorOccurred
                            if (error != null) {
                                Log.e(TAG, ErrorDetail.INFERENCE_FAILED.message, error)
                                call.respond(HttpStatusCode.InternalServerError, ErrorResponse(clientError(error, ErrorDetail.INFERENCE_FAILED)))
                                return@post
                            }

                            val text = finalResponse
                            val usage = finalUsage
                            if (text == null || usage == null) {
                                call.respond(HttpStatusCode.InternalServerError, ErrorResponse(ErrorDetail.EMPTY_RESPONSE))
                                return@post
                            }

                            val response = ChatCompletionResponse(
                                id = "chatcmpl-${UUID.randomUUID()}",
                                created = System.currentTimeMillis() / 1000,
                                model = modelId,
                                choices = listOf(
                                    Choice(
                                        index = 0,
                                        message = ChatMessageResponse(
                                            role = "assistant",
                                            content = text.takeIf { toolCalls.isEmpty() || it.isNotBlank() },
                                            tool_calls = toolCalls.takeIf { it.isNotEmpty() }?.let { calls -> OpenAIToolMapper.toOpenAiToolCalls(calls).map { it.copy(index = null) } }, // index is for streaming only
                                            reasoning_content = reasoning.toString().takeIf { it.isNotEmpty() }
                                        ),
                                        finish_reason = FinishReason.of(toolCalls.isNotEmpty(), usage.completionTokens, request.maxOutputTokens, finalStopped)
                                    )
                                ),
                                usage = usage.toUsage()
                            )

                            call.respond(response)
                        }

                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: InvalidRequestBodyException) {
                        // Never the exception message: it can name internal classes or echo the input.
                        Log.w(TAG, "Rejected request body: ${e.causeClass}")
                        call.respond(HttpStatusCode.BadRequest, ErrorResponse(ErrorDetail.INVALID_REQUEST_BODY))
                    } catch (e: ModelNotLoadedException) {
                        // The model was unloaded between the route and the engine call (a non-streaming reply; a stream has begun).
                        Log.w(TAG, "The model was unloaded while the request ran")
                        call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(ErrorDetail.MODEL_NOT_LOADED.copy(param = ErrorDetail.PARAM_MODEL)))
                    } catch (e: Exception) {
                        Log.e(TAG, "Error processing request", e)
                        call.respond(HttpStatusCode.BadRequest, ErrorResponse(clientError(e, ErrorDetail.BAD_REQUEST)))
                    } finally {
                        activeRequests.decrementAndGet()
                        servedModelId?.let { heldByModel[it]?.decrementAndGet() }
                    }
                }

                // Embeddings: the model's own lock and held-request cap (EmbeddingModelManager) apply, not the chat cap; /v1/load counts them
                post("/embeddings") {
                    val token = extractToken(call.request.header("Authorization"))
                    if (!isValidToken(token)) {
                        call.respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorDetail.INVALID_API_KEY))
                        return@post
                    }
                    // The model that serves the request is counted for it from the route until the reply is sent or the client leaves.
                    var countedModelId: String? = null
                    try {
                        val request = receiveEmbeddingRequest(call)
                        val route = router.resolveEmbedding(request.modelId)
                        if (route is ModelRouter.Route.Refused) {
                            if (route.retryAfter) call.response.headers.append(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                            call.respond(route.status, ErrorResponse(route.error))
                            return@post
                        }
                        val embedding = route as ModelRouter.Route.Embedding
                        countedModelId = embedding.entry.id
                        activeEmbeddings.incrementAndGet()
                        heldByModel.getOrPut(embedding.entry.id) { AtomicInteger(0) }.incrementAndGet()
                        val fullDimension = embedding.manager.dimension ?: embedding.entry.dimension
                        val outcome = EmbeddingRequestValidator.validate(request, fullDimension, embedding.entry.inputs)
                        val job = outcome.job
                        if (job == null) {
                            call.respond(HttpStatusCode.BadRequest, ErrorResponse(outcome.error ?: ErrorDetail.INVALID_REQUEST_BODY))
                            return@post
                        }
                        // The full length is no cut: the engine is only asked to cut to a shorter vector.
                        val options = EmbeddingRequestOptions(
                            normalize = true,
                            outputSize = job.dimensions?.takeIf { fullDimension == null || it < fullDimension }
                        )
                        var vectors: List<FloatArray>? = null
                        var failure: Exception? = null
                        val clientGone = java.util.concurrent.atomic.AtomicBoolean(false)
                        // The call is a child job so a client that leaves while it waits for the model's lock leaves the queue.
                        coroutineScope {
                            val work = launch {
                                try {
                                    vectors = embedding.manager.embedParts(job.items, options)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    failure = e
                                }
                            }
                            val watcher = onClientGone(call) {
                                clientGone.set(true)
                                work.cancel()
                            }
                            try {
                                work.join()
                            } finally {
                                watcher?.dispose()
                            }
                        }
                        if (clientGone.get()) {
                            Log.i(TAG, CLIENT_GONE_LOG)
                            return@post
                        }
                        val error = failure
                        if (error != null) {
                            val (status, detail) = embeddingFailure(error)
                            if (detail == ErrorDetail.SERVER_BUSY) call.response.headers.append(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                            call.respond(status, ErrorResponse(detail))
                            return@post
                        }
                        val expectedLength = options.outputSize ?: fullDimension
                        val result = vectors
                        if (result == null || result.size != job.items.size ||
                            result.any { it.isEmpty() || (expectedLength != null && it.size != expectedLength) }
                        ) {
                            Log.e(TAG, "The embedding engine returned vectors of an unexpected number or length")
                            call.respond(HttpStatusCode.InternalServerError, ErrorResponse(ErrorDetail.INFERENCE_FAILED))
                            return@post
                        }
                        // A NaN or infinity cannot be written as JSON (Gson would write it as a bare word): an engine failure.
                        if (result.any { vector -> vector.any { !it.isFinite() } }) {
                            Log.e(TAG, "An embedding held a value JSON cannot carry")
                            call.respond(HttpStatusCode.InternalServerError, ErrorResponse(ErrorDetail.INFERENCE_FAILED))
                            return@post
                        }
                        val body = embeddingGson.toJson(
                            EmbeddingResponse(
                                data = result.mapIndexed { index, vector ->
                                    EmbeddingData(index = index, embedding = if (job.base64) EmbeddingEncoding.toBase64(vector) else vector)
                                },
                                model = embedding.entry.id
                            ).toJsonTree()
                        )
                        call.respondText(body, ContentType.Application.Json)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: InvalidRequestBodyException) {
                        Log.w(TAG, "Rejected request body: ${e.causeClass}")
                        call.respond(HttpStatusCode.BadRequest, ErrorResponse(ErrorDetail.INVALID_REQUEST_BODY))
                    } catch (e: Exception) {
                        // Anything unforeseen outside the engine call: the fixed message, the class in the log
                        Log.e(TAG, "Embeddings request failed: ${e.javaClass.simpleName}")
                        call.respond(HttpStatusCode.InternalServerError, ErrorResponse(ErrorDetail.INFERENCE_FAILED))
                    } finally {
                        countedModelId?.let {
                            activeEmbeddings.decrementAndGet()
                            heldByModel[it]?.decrementAndGet()
                        }
                    }
                }

                // List Models
                get("/models") {
                    val token = extractToken(call.request.header("Authorization"))
                    if (!isValidToken(token)) {
                        call.respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorDetail.INVALID_API_KEY))
                        return@get
                    }

                    // One read of the ready models; a model closing at that moment may show no backend.
                    // No model (also while one reloads) is an empty list, so a client can tell it from a server error.
                    call.respond(ModelListResponse(data = ModelInfo.inListOrder(modelsSource())))
                }

                // Retrieve a Model
                get("/models/{id}") {
                    val token = extractToken(call.request.header("Authorization"))
                    if (!isValidToken(token)) {
                        call.respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorDetail.INVALID_API_KEY))
                        return@get
                    }

                    val id = call.parameters["id"].orEmpty()
                    val model = modelsSource().firstOrNull { it.id == id }
                    if (model == null) {
                        call.respond(HttpStatusCode.NotFound, ErrorResponse(ErrorDetail.modelNotFound(id)))
                        return@get
                    }
                    call.respond(model)
                }

                // Health Check
                get("/health") { respondHealth(call) }

                // Get Load
                get("/load") {
                    val token = extractToken(call.request.header("Authorization"))
                    if (!isValidToken(token)) {
                        call.respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorDetail.INVALID_API_KEY))
                        return@get
                    }

                    val ready = readyModels()
                    if (ready.isEmpty()) {
                        call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(ErrorDetail.MODEL_NOT_LOADED))
                        return@get
                    }

                    call.respond(LoadResponse(activeRequests.get() + activeEmbeddings.get(), ready.associateWith { heldByModel[it]?.get() ?: 0 }))
                }
            }

            // Health check at root (the same handler as /v1/health)
            get("/health") { respondHealth(call) }

            // Anything no route above answers: an unknown path, or a known path with another method. Under /v1 the token
            // is checked first, so an unauthenticated client learns nothing about which routes exist.
            route("{...}") {
                handle {
                    val path = call.request.path()
                    if (isUnderV1(path) && !isValidToken(extractToken(call.request.header("Authorization")))) {
                        call.respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorDetail.INVALID_API_KEY))
                        return@handle
                    }
                    call.respond(HttpStatusCode.NotFound, ErrorResponse(ErrorDetail.unknownUrl(call.request.httpMethod.value, path)))
                }
            }
        }
    }

    /** Whether [path]'s first segment is `v1` once percent-decoded, as the router matches it (`/%76%31/x` is `/v1/x`); an undecodable one counts as `v1`. */
    private fun isUnderV1(path: String): Boolean {
        val first = path.removePrefix("/").substringBefore('/')
        return try {
            first.decodeURLPart() == V1
        } catch (e: URLDecodeException) {
            true
        }
    }

    /** `/health` and `/v1/health`: 200 while at least one model is ready, else 503 `model_not_loaded`. */
    private suspend fun respondHealth(call: ApplicationCall) {
        val token = extractToken(call.request.header("Authorization"))
        if (!isValidToken(token)) {
            call.respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorDetail.INVALID_API_KEY))
            return
        }
        if (readyModels().isNotEmpty()) {
            call.respond(HealthResponse("ok"))
        } else {
            call.respond(HttpStatusCode.ServiceUnavailable, ErrorResponse(ErrorDetail.MODEL_NOT_LOADED))
        }
    }

    private fun extractToken(header: String?): String? {
        if (header == null) return null
        return if (header.startsWith("Bearer ", ignoreCase = true)) {
            header.substring(7).trim()
        } else {
            header.trim()
        }
    }

    /** The request body could not be read as a chat request; carries only the class name of the cause. */
    private class InvalidRequestBodyException(val causeClass: String) : Exception(ErrorDetail.INVALID_REQUEST_BODY.message)

    /**
     * Reads the chat request. Anything that goes wrong (malformed JSON, wrong types, an empty body, a wrong content
     * type) or a missing required field (Gson leaves a non-null Kotlin property null) becomes [InvalidRequestBodyException].
     */
    private suspend fun receiveChatRequest(call: ApplicationCall): ChatCompletionRequest {
        try {
            val request = call.receive<ChatCompletionRequest>()
            // Gson can leave these null although the types say otherwise
            val messages: List<ChatMessage?>? = request.messages
            if (messages == null || messages.any { it == null || (it.role as String?) == null }) {
                throw InvalidRequestBodyException("MissingField")
            }
            return request
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidRequestBodyException) {
            throw e
        } catch (e: Exception) {
            throw InvalidRequestBodyException(e.javaClass.simpleName)
        }
    }

    /** The body could not be read as an embeddings request; carries only the class name of the cause. */
    private suspend fun receiveEmbeddingRequest(call: ApplicationCall): EmbeddingRequest {
        try {
            val request: EmbeddingRequest? = call.receive<EmbeddingRequest>()
            if (request == null) throw InvalidRequestBodyException("MissingBody")
            val model = request.model
            if (model != null && !model.isJsonNull && !(model.isJsonPrimitive && model.asJsonPrimitive.isString)) {
                throw InvalidRequestBodyException("ModelNotAString")
            }
            return request
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidRequestBodyException) {
            throw e
        } catch (e: Exception) {
            throw InvalidRequestBodyException(e.javaClass.simpleName)
        }
    }

    /** The status and catalogue entry for a failed embedding call; the exception's own text goes to the log only. */
    private fun embeddingFailure(error: Exception): Pair<HttpStatusCode, ErrorDetail> = when (error) {
        is EngineBusyException -> HttpStatusCode.ServiceUnavailable to ErrorDetail.SERVER_BUSY
        is ModelNotLoadedException -> HttpStatusCode.ServiceUnavailable to ErrorDetail.MODEL_NOT_LOADED.copy(param = ErrorDetail.PARAM_MODEL)
        is EmbeddingInputTooLongException ->
            HttpStatusCode.BadRequest to ErrorDetail.invalidRequest(EmbeddingInputTooLongException.MESSAGE).copy(param = EmbeddingRequestValidator.PARAM_INPUT)
        is EmbeddingMediaUndecodableException ->
            HttpStatusCode.BadRequest to ErrorDetail.invalidRequest(EmbeddingMediaUndecodableException.MESSAGE).copy(param = EmbeddingRequestValidator.PARAM_INPUT)
        else -> {
            // The class only: a native message could carry the input.
            Log.e(TAG, "Embedding failed: ${error.javaClass.simpleName}")
            HttpStatusCode.InternalServerError to ErrorDetail.INFERENCE_FAILED
        }
    }

    companion object {
        private const val TAG = "OpenAIServer"

        /** Netty's response write timeout (10 s by default), raised past the generation limit: a stream whose first token follows a long prefill is not idle. */
        internal const val RESPONSE_WRITE_TIMEOUT_SECONDS = 660

        /** The first path segment of the API routes. */
        private const val V1 = "v1"

        /** The port the server listens on. */
        const val PORT = 8080

        /** The default bind: only apps on this phone can connect. */
        const val LOOPBACK_HOST = "127.0.0.1"

        /** The bind when "Allow other devices on the network" is on. */
        const val ALL_INTERFACES_HOST = "0.0.0.0"

        /** The address to bind for the network setting. */
        fun hostFor(allowNetwork: Boolean): String = if (allowNetwork) ALL_INTERFACES_HOST else LOOPBACK_HOST

        /** Logged when a client disconnect cancels a generation. */
        private const val CLIENT_GONE_LOG = "Generation cancelled (client disconnected)"

        /** Serialises [ErrorResponse] for SSE events: one line, `param` kept as null. */
        internal val errorGson: Gson = GsonBuilder().registerTypeAdapter(ErrorDetail::class.java, ErrorDetailAdapter()).create()

        /**
         * Writes an embeddings response: compact, so a batch of long vectors is not padded with whitespace, and with no HTML
         * escaping, so the `=` padding of a base64 vector stays `=` (Gson writes `\u003d` otherwise).
         */
        internal val embeddingGson: Gson = GsonBuilder().disableHtmlEscaping().create()

        /** The catalogue entry a client may see for [error], otherwise [fallback]; see [ErrorDetail.of]. */
        internal fun clientError(error: Throwable, fallback: ErrorDetail): ErrorDetail = ErrorDetail.of(error, fallback)

        /** One running chat request plus three waiting; the next is refused with 503. */
        const val MAX_ACTIVE_CHAT_REQUESTS = 4

        /** How long a request may wait for the engine before a 503. */
        const val QUEUE_WAIT_MS = 120_000L

        /** How long one generation may run before it is stopped with a 504. */
        const val GENERATION_TIMEOUT_MS = 600_000L

        private const val RETRY_AFTER_SECONDS = "5"

        /**
         * Ends a stream whose client has gone: closes [channel] so the writer stops and, only if this call closed it,
         * cancels the generation [job]. A channel already closed by the reply's end or an error means the stream had
         * finished, so the job is left alone (a finished reply can still go into the conversation cache). A client that
         * leaves after the engine finished but before the reply's end reached the channel still cancels the job, so that
         * conversation is closed instead of cached. Returns true when it cancelled the job.
         */
        internal fun stopForGoneClient(channel: SendChannel<String>, job: Job): Boolean {
            if (!channel.close()) return false
            Log.i(TAG, CLIENT_GONE_LOG)
            job.cancel()
            return true
        }

        /**
         * Copies [channel] to the client with [write]. If a write fails because the client disconnected, cancels the
         * generation [job] (which cancels native decoding) and, for a cancellation-style failure, rethrows it.
         */
        internal suspend fun forwardChunks(channel: ReceiveChannel<String>, job: Job, write: (String) -> Unit) {
            try {
                for (msg in channel) write(msg)
            } catch (e: IOException) {
                Log.i(TAG, CLIENT_GONE_LOG)
                job.cancel()
            } catch (e: CancellationException) {
                // Ktor reports a write to an already closed channel this way too.
                Log.i(TAG, CLIENT_GONE_LOG)
                job.cancel()
                throw e
            }
        }
    }
}

// Additional Data Classes needed for the Server

data class ChatCompletionChunk(
    val id: String,
    val `object`: String = "chat.completion.chunk",
    val created: Long,
    val model: String,
    val choices: List<ChunkChoice>,
    val usage: Usage? = null
)

data class ChunkChoice(
    val index: Int,
    val delta: ChunkDelta,
    val finish_reason: String?
)

data class ChunkDelta(
    val content: String? = null,
    val role: String? = null,
    val reasoning_content: String? = null,
    val tool_calls: List<ToolCallDto>? = null
)
