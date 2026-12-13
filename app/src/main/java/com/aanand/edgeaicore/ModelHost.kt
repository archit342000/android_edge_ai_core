package com.aanand.edgeaicore

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/** A step of loading one model, for the service to show; embedding models only pass INITIALIZING and VERIFYING. */
enum class LoadStep { INITIALIZING, VERIFYING, GPU_FALLBACK }

/** A model's load took longer than allowed. It is that model's failure alone, not a cancellation of the caller. */
class LoadTimeoutException(cause: Throwable?) : Exception("Loading took too long", cause)

/** The model loaded but did not answer its readiness check. */
class ReadinessFailedException(cause: Throwable?) : Exception("The model did not answer its readiness check", cause)

/**
 * What the service wants to happen around a native load.
 * @property onStep a step started
 * @property armGuard before a native load of the entry with this id (the service sets its crash guard)
 * @property disarmGuard after the load and its readiness check, whatever the outcome
 */
class LoadHooks(
    val onStep: (LoadStep) -> Unit = {},
    val armGuard: (String) -> Unit = {},
    val disarmGuard: () -> Unit = {}
)

/**
 * The loaded models: one manager per loaded entry (an [AiEngineManager] for chat, an [EmbeddingModelManager] for embedding),
 * each with its own engine and lock, so the models do not wait for each other. The [registry] holds the list and the states.
 *
 * Loading checks memory first ([MemoryPolicy]): a model that cannot fit at all is refused; one that merely may need Android to
 * close background apps loads. Never unloads another model to make room. A model that fails is
 * [EntryState.FAILED] with its reason; the others keep serving.
 */
class ModelHost(
    val registry: ModelRegistry,
    private val memory: MemoryReader,
    private val chatFactory: () -> AiEngineManager = { AiEngineManager() },
    private val embeddingFactory: () -> EmbeddingModelManager = { EmbeddingModelManager() }
) {
    private val chats = ConcurrentHashMap<String, AiEngineManager>()
    private val embeddings = ConcurrentHashMap<String, EmbeddingModelManager>()

    /** One lock per entry id: a load, an unload and a remove of the same model run one at a time, never interleaved. */
    private val entryLocks = ConcurrentHashMap<String, Mutex>()
    private fun lockOf(id: String) = entryLocks.getOrPut(id) { Mutex() }

    /** Readiness-check attempt counts; tests shorten them. */
    @Volatile internal var pingAttempts: Int = PING_ATTEMPTS
    @Volatile internal var gpuPingAttempts: Int = GPU_PING_ATTEMPTS
    @Volatile internal var loadTimeoutMs: Long = AiEngineManager.LOAD_TIMEOUT_MS

    fun chatManager(id: String): AiEngineManager? = chats[id]
    fun embeddingManager(id: String): EmbeddingModelManager? = embeddings[id]

    /** The chat model the one-model API serves today: the first chat entry (in registry order) that is READY. */
    fun primaryChat(): AiEngineManager? = primaryChatEntry()?.let { chats[it.id] }

    /** The registry entry of [primaryChat]. */
    fun primaryChatEntry(): ModelEntry? =
        registry.snapshot().firstOrNull { it.kind == EntryKind.CHAT && it.state == EntryState.READY && chats.containsKey(it.id) }

    /**
     * The model list a client sees: one entry per READY model this host holds, chat models first, then embedding models, each
     * by id. A model that is loading, unloaded or failed is not listed (listed means usable now).
     */
    fun readyModels(): List<ModelInfo> {
        val listed = registry.snapshot().filter { it.state == EntryState.READY }.mapNotNull { entry ->
            val info = when (entry.kind) {
                EntryKind.CHAT -> chats[entry.id]?.let { manager ->
                    manager.loadedModel?.let { ModelInfo.from(it, manager.activeBackend) }
                }
                EntryKind.EMBEDDING -> embeddings[entry.id]?.let { manager ->
                    manager.loadedAtSeconds?.let { created ->
                        ModelInfo.fromEmbedding(entry.id, created, manager.activeBackend, entry.inputs, manager.dimension ?: entry.dimension)
                    }
                }
            }
            // Normal for a moment while a model unloads (the engine leaves before the state does).
            if (info == null) Log.d(TAG, "A ready model has no engine state to list (id length ${entry.id.length})")
            info
        }
        return ModelInfo.inListOrder(listed)
    }

    /** True while any entry is loading or ready. */
    fun anyInUse(): Boolean = registry.snapshot().any { it.state == EntryState.LOADING || it.state == EntryState.READY }

    fun anyReady(): Boolean = registry.snapshot().any { it.state == EntryState.READY }

    /** Every chat manager the host created and still holds (loaded, loading or failed). */
    fun chatManagers(): List<AiEngineManager> = chats.values.toList()

    /**
     * Loads the entry [id]: memory check, then the engine, then its readiness check. On success the entry is READY.
     * Any failure leaves it FAILED with a plain reason and nothing of it loaded, and is rethrown so the caller can say why.
     * An entry that is already READY is left as it is, unless [reload] asks the engine to be asked again (a start with
     * settings that may have changed; the chat engine reloads only when its request differs, and the memory check is skipped
     * because the model's memory is already counted).
     *
     * @throws MemoryShortException memory is short ([MemoryPolicy]); nothing was touched
     * @throws UnsupportedModelException the file is not a model the app can serve
     * @throws java.io.FileNotFoundException the file is gone
     * @throws ReadinessFailedException the model loaded but did not answer
     */
    suspend fun load(id: String, cacheDir: String?, hooks: LoadHooks = LoadHooks(), reload: Boolean = false) {
        lockOf(id).withLock { loadLocked(id, cacheDir, hooks, reload) }
    }

    private suspend fun loadLocked(id: String, cacheDir: String?, hooks: LoadHooks, reload: Boolean) {
        val entry = registry.get(id) ?: throw UnknownModelException(id)
        // READY counts only while this host holds the engine: a state left by an earlier service instance is not a loaded model.
        val wasReady = entry.state == EntryState.READY && (chats.containsKey(id) || embeddings.containsKey(id))
        if (wasReady && !reload) return
        registry.setState(id, EntryState.LOADING)
        try {
            if (!java.io.File(entry.path).exists()) throw java.io.FileNotFoundException("Model file not found")
            if (!wasReady) {
                val loaded = registry.snapshot().filter { it.state == EntryState.READY && it.id != id }
                MemoryPolicy.check(memory.totalBytes(), loaded, listOf(entry))
                if (MemoryPolicy.warns(memory.availableBytes(), memory.totalBytes(), listOf(entry))) {
                    Log.w(TAG, "Loading $id with little memory available: Android may close background apps to make room")
                }
            }
            when (entry.kind) {
                EntryKind.CHAT -> loadChat(entry, cacheDir, hooks)
                EntryKind.EMBEDDING -> loadEmbedding(entry, cacheDir, hooks)
            }
            refreshFacts(entry)
            registry.setState(id, EntryState.READY)
            registry.setActiveBackend(id, chats[id]?.activeBackend ?: embeddings[id]?.activeBackend)
        } catch (e: TimeoutCancellationException) {
            // A timeout is this model's failure; the caller (and the models still to load) carry on.
            val timeout = LoadTimeoutException(e)
            fail(entry, "Loading took too long", timeout)
            throw timeout
        } catch (e: CancellationException) {
            discard(entry)
            registry.setState(id, EntryState.UNLOADED)
            throw e
        } catch (e: MemoryShortException) {
            Log.w(TAG, "Refusing to load a model: ${e.freeBytes} bytes free, about ${e.neededBytes} needed")
            registry.setRefused(id, e.message ?: REASON_MEMORY, e.freeBytes, e.neededBytes)
            throw e
        } catch (e: Exception) {
            fail(entry, reasonOf(e), e)
            throw e
        }
    }

    /** What a loaded chat model says about itself (its inputs) replaces what was guessed when the entry was made. */
    private fun refreshFacts(entry: ModelEntry) {
        val capabilities = chats[entry.id]?.modelCapabilities ?: return
        registry.update(entry.id) {
            it.copy(inputs = InputModes(capabilities.supportsText, capabilities.supportsVision, capabilities.supportsAudio))
        }
    }

    private suspend fun fail(entry: ModelEntry, reason: String, cause: Throwable) {
        Log.e(TAG, "A model failed to load: $reason", cause)
        registry.setState(entry.id, EntryState.FAILED, reason)
        discard(entry)
    }

    /** Nothing of a failed or abandoned load stays in memory: its engine closes once the calls on it finish. */
    private suspend fun discard(entry: ModelEntry) {
        withContext(NonCancellable) {
            chats.remove(entry.id)?.closeWhenIdle(DISCARD_WAIT_MS)
            embeddings.remove(entry.id)?.closeWhenIdle(DISCARD_WAIT_MS)
        }
    }

    private fun reasonOf(e: Exception): String = when (e) {
        is UnsupportedModelException -> e.message ?: REASON_FAILED
        is java.io.FileNotFoundException -> "The model file is missing"
        is ReadinessFailedException -> "The model loaded but did not answer"
        is IllegalStateException -> "The model's answer was not what its file says"
        else -> REASON_FAILED
    }

    private suspend fun loadChat(entry: ModelEntry, cacheDir: String?, hooks: LoadHooks) {
        val manager = chats.getOrPut(entry.id) { chatFactory() }
        val speculative = SpeculativeDecodingOption.fromStored(entry.speculative)
        val vision = EncoderBackendOption.fromStored(entry.visionBackend)
        val audio = EncoderBackendOption.fromStored(entry.audioBackend)
        hooks.onStep(LoadStep.INITIALIZING)
        hooks.armGuard(entry.id)
        try {
            withTimeout(loadTimeoutMs) { manager.loadModel(entry.path, entry.backend, cacheDir, entry.maxNumTokens, speculative, vision, audio) }
            hooks.onStep(LoadStep.VERIFYING)
            var error = verifyChat(manager)
            val fallback = if (error != null) BackendFallbackPolicy.next(manager.activeBackend ?: "") else null
            if (error != null && fallback != null) {
                Log.w(TAG, "GPU readiness failed, falling back to CPU: ${error.message}")
                hooks.onStep(LoadStep.GPU_FALLBACK)
                hooks.armGuard(entry.id)
                withTimeout(loadTimeoutMs) { manager.fallBackToCpu(entry.path, cacheDir, entry.maxNumTokens, speculative, vision, audio) }
                error = verifyChat(manager)
            }
            if (error != null) throw ReadinessFailedException(error)
        } finally {
            hooks.disarmGuard()
        }
    }

    private suspend fun verifyChat(manager: AiEngineManager): Throwable? {
        val attempts = if (manager.activeBackend == BackendFallbackPolicy.GPU) gpuPingAttempts else pingAttempts
        return manager.verifyReady(attempts) { attempt, error ->
            if (error == null) Log.d(TAG, "Ping response (attempt $attempt): Success")
            else Log.d(TAG, "Ping failed (attempt $attempt): ${error.message}")
        }
    }

    private suspend fun loadEmbedding(entry: ModelEntry, cacheDir: String?, hooks: LoadHooks) {
        val manager = embeddings.getOrPut(entry.id) { embeddingFactory() }
        hooks.onStep(LoadStep.INITIALIZING)
        hooks.armGuard(entry.id)
        try {
            hooks.onStep(LoadStep.VERIFYING)
            withTimeout(loadTimeoutMs) { manager.load(entry, cacheDir) }
        } finally {
            hooks.disarmGuard()
        }
    }

    /**
     * Unloads the entry [id]: its engine is closed once the requests in flight on it finish (after [waitMs] it is closed
     * anyway). Only that model's engine closes. The entry stays in the registry, UNLOADED, with `keepLoaded` as it was.
     */
    suspend fun unload(id: String, waitMs: Long = UNLOAD_WAIT_MS) {
        registry.get(id) ?: throw UnknownModelException(id)
        // After a load of the same model that is still running, never during it.
        lockOf(id).withLock {
            chats.remove(id)?.closeWhenIdle(waitMs)
            embeddings.remove(id)?.closeWhenIdle(waitMs)
            registry.setState(id, EntryState.UNLOADED)
        }
    }

    /**
     * Unloads [id] and then removes its entry; the returned entry names the file the caller deletes. The file is never
     * touched before the model is unloaded.
     */
    suspend fun remove(id: String, waitMs: Long = UNLOAD_WAIT_MS): ModelEntry {
        unload(id, waitMs)
        return registry.remove(id)
    }

    /**
     * Closes every engine when the service ends: each once its requests finish, at most [timeoutMs] each. The registry's
     * states are not touched (a newer service instance may already own them; a stop resets them, [ModelRegistry.resetStates]).
     */
    suspend fun closeAll(timeoutMs: Long) {
        chats.values.toList().forEach { it.closeWhenIdle(timeoutMs) }
        embeddings.values.toList().forEach { it.closeWhenIdle(timeoutMs) }
        chats.clear()
        embeddings.clear()
    }

    companion object {
        private const val TAG = "ModelHost"
        private const val REASON_FAILED = "The model could not be loaded"
        private const val REASON_MEMORY = "Not enough memory to load this model"
        /** How long a failed or abandoned load waits for calls on its engine before closing it. */
        private const val DISCARD_WAIT_MS = 5_000L
        const val PING_ATTEMPTS = 10
        const val GPU_PING_ATTEMPTS = 2

        /** How long an unload waits for the requests in flight: the generation cap and a margin. */
        const val UNLOAD_WAIT_MS = OpenAIServer.GENERATION_TIMEOUT_MS + 30_000L
    }
}
