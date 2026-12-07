package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BenchmarkInfo
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall

// Shared fakes for AiEngineManagerTest and OpenAIServerTest: no native library or model needed.

/** Fake conversation: replies with [chunks], or fails with [failure]. */
class FakeConversation(
    private val chunks: List<String>,
    private val failure: Throwable?,
    /** When true the reply never ends until [cancelProcess], which then ends it with a cancellation error like the native engine. */
    private val hangUntilCancelled: Boolean = false,
    /** Runs at the end of [sendMessageAsync], to simulate a cancel that lands right after the send. */
    private val onSend: (() -> Unit)? = null,
    /** Counts the fake reports after a generation: prefilled tokens, decoded tokens, tokens in the KV cache. */
    private val counts: Triple<Int, Int, Int> = Triple(7, 3, 10),
    /** When set, reading the token counts throws it. */
    private val usageFailure: Throwable? = null,
    /** Tool calls the fake model returns with its reply. */
    private val toolCalls: List<ToolCall> = emptyList(),
    /** Thinking text the fake model returns on the `thought` channel before its reply. */
    private val thinking: String? = null
) : LlmConversation {
    @Volatile var closed = false
    @Volatile var sent = 0
    @Volatile private var pending: MessageCallback? = null

    override fun getTokenCount(): Int {
        usageFailure?.let { throw it }
        return counts.third
    }

    override fun getBenchmarkInfo(): BenchmarkInfo {
        usageFailure?.let { throw it }
        return BenchmarkInfo(
            initTimeInSecond = 0.0,
            timeToFirstTokenInSecond = 0.0,
            lastPrefillTokenCount = counts.first,
            lastDecodeTokenCount = counts.second,
            lastPrefillTokensPerSecond = 0.0,
            lastDecodeTokensPerSecond = 0.0
        )
    }
    override val isAlive: Boolean get() = !closed

    /** The per-request options of the last message sent. */
    @Volatile var lastOptions: GenerationOptions? = null
    /** The per-request response format, thinking and message of the last send. */
    var lastResponseFormat: ResponseFormat? = null
    var lastThinking: ThinkingConfig? = null
    var lastMessage: Message? = null

    override fun sendMessageAsync(
        message: Message,
        callback: MessageCallback,
        options: GenerationOptions,
        responseFormat: ResponseFormat?,
        thinkingConfig: ThinkingConfig?
    ) {
        lastOptions = options
        lastResponseFormat = responseFormat
        lastThinking = thinkingConfig
        lastMessage = message
        if (hangUntilCancelled) {
            pending = callback
            sent++
            onSend?.invoke()
            return
        }
        sent++
        if (failure != null) {
            callback.onError(failure)
            return
        }
        thinking?.let { callback.onMessage(Message.model(Contents.of(emptyList<Content>()), emptyList(), mapOf("thought" to it))) }
        for (chunk in chunks) {
            if (stopEmitting) break
            callback.onMessage(Message.model(Contents.of(Content.Text(chunk))))
        }
        if (toolCalls.isNotEmpty() && !stopEmitting) callback.onMessage(Message.model(Contents.of(emptyList<Content>()), toolCalls))
        // A cancel during the reply ends it with a cancellation error (like the native engine) or, in the other mode, normally.
        if (stopEmitting && endWithErrorOnCancel) callback.onError(kotlinx.coroutines.CancellationException("cancelled")) else callback.onDone()
    }

    var cancelCount = 0

    /** True after [cancelProcess] interrupted a reply that was being emitted; no more chunks follow. */
    @Volatile var stopEmitting = false
    /** When true a cancel during the reply ends it with an error, otherwise with a normal done. */
    @Volatile var endWithErrorOnCancel = false

    override fun cancelProcess() {
        cancelCount++
        if (pending == null) stopEmitting = true
        pending?.onError(kotlinx.coroutines.CancellationException("cancelled"))
        pending = null
    }

    override fun close() {
        closed = true
    }
}

class FakeEngine(
    private val chunks: List<String>,
    private val failure: Throwable?,
    /** Conversations created while this is true hang until cancelled (see [FakeConversation]). */
    @Volatile var hangUntilCancelled: Boolean = false,
    private val counts: Triple<Int, Int, Int> = Triple(7, 3, 10),
    private val usageFailure: Throwable? = null,
    private val toolCalls: List<ToolCall> = emptyList(),
    private val thinking: String? = null
) : LlmEngine {
    /** Runs inside [createConversation], to simulate a cancel while the conversation is being built. */
    @Volatile var onCreateConversation: (() -> Unit)? = null
    /** Passed to conversations created from now on (see [FakeConversation]). */
    @Volatile var onSendMessage: (() -> Unit)? = null
    /** Passed to conversations created from now on: how a cancel during their reply ends it. */
    @Volatile var endWithErrorOnCancel = false
    val conversations = java.util.concurrent.CopyOnWriteArrayList<FakeConversation>()
    /** The config of every conversation created, in order. */
    val conversationConfigs = java.util.concurrent.CopyOnWriteArrayList<ConversationConfig>()
    /** The sampler seed of every conversation created, in order. */
    val conversationSeeds = java.util.concurrent.CopyOnWriteArrayList<Int>()
    var closed = false

    override fun createConversation(config: ConversationConfig): LlmConversation {
        conversationConfigs.add(config)
        conversationSeeds.add(config.samplerConfig?.seed ?: 0)
        onCreateConversation?.invoke()
        return FakeConversation(chunks, failure, hangUntilCancelled, onSendMessage, counts, usageFailure, toolCalls, thinking).also { it.endWithErrorOnCancel = endWithErrorOnCancel; conversations.add(it) }
    }

    override fun close() {
        closed = true
    }
}

class FakeEngineFactory(
    private val chunks: List<String> = listOf("Hel", "lo"),
    private val failure: Throwable? = null,
    private val failOnGpu: Boolean = false,
    private val hangUntilCancelled: Boolean = false,
    private val counts: Triple<Int, Int, Int> = Triple(7, 3, 10),
    private val usageFailure: Throwable? = null,
    private val toolCalls: List<ToolCall> = emptyList(),
    private val thinking: String? = null,
    /** Creations (counted from 1, in order of the calls, failing ones included) that throw. */
    private val failOnCreation: Set<Int> = emptySet(),
    /** Called with the creation number and the new engine, after it is created and before it is returned. */
    private val onCreate: ((Int, FakeEngine) -> Unit)? = null
) : (EngineConfig) -> LlmEngine {
    val configs = java.util.concurrent.CopyOnWriteArrayList<EngineConfig>()
    /** Every engine created, in order. */
    val engines = java.util.concurrent.CopyOnWriteArrayList<FakeEngine>()
    /** `ExperimentalFlags.enableBenchmark` as it was when each engine was created (the flag is read at creation). */
    val benchmarkFlagAtCreation = mutableListOf<Boolean>()
    lateinit var engine: FakeEngine

    override fun invoke(config: EngineConfig): LlmEngine {
        configs.add(config)
        @OptIn(ExperimentalApi::class)
        benchmarkFlagAtCreation.add(ExperimentalFlags.enableBenchmark)
        if (failOnGpu && config.backend is Backend.GPU) {
            throw IllegalStateException("GPU unavailable")
        }
        val number = configs.size
        if (number in failOnCreation) throw IllegalStateException("Creation $number failed")
        val created = FakeEngine(chunks, failure, hangUntilCancelled, counts, usageFailure, toolCalls, thinking)
        engine = created
        engines.add(created)
        onCreate?.invoke(number, created)
        return created
    }
}

/** A model every test accepts: an LLM with text, vision and audio input. */
val FULL_LLM = ModelCapabilities(
    ModelKind.LLM, supportsText = true, supportsVision = true, supportsAudio = true,
    supportsTools = true, supportsThinking = true,
    visionBackends = listOf(com.google.ai.edge.litertlm.BackendType.CPU, com.google.ai.edge.litertlm.BackendType.GPU),
    audioBackends = listOf(com.google.ai.edge.litertlm.BackendType.CPU, com.google.ai.edge.litertlm.BackendType.GPU)
)

/** An [AiEngineManager] whose model inspection is faked, so tests need no native library or model file. */
fun newManager(
    engineFactory: (EngineConfig) -> LlmEngine,
    capabilities: (String) -> ModelCapabilities = { FULL_LLM }
): AiEngineManager = AiEngineManager(engineFactory).also { it.modelInspector = capabilities }

/** The text of a conversation config's system instruction, or null when it has none. */
fun ConversationConfig.systemInstructionText(): String? =
    systemInstruction?.contents?.filterIsInstance<Content.Text>()?.joinToString("") { it.text }
