package com.aanand.edgeaicore

import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Fake embedding engine: no native library or model. Returns [dimension] values per item, or a wrong length, or blocks. */
class FakeEmbeddingEngine(
    private val dimension: Int = 4,
    /** When set, every call blocks until this latch opens (to hold the lock). */
    private val gate: CountDownLatch? = null,
    private val failure: Throwable? = null,
    /** Values returned instead of [dimension] when set (a model that disagrees with its file). */
    private val returnedLength: Int? = null
) : EmbeddingModelEngine {
    val calls = CopyOnWriteArrayList<List<String>>()
    val options = CopyOnWriteArrayList<EmbeddingRequestOptions>()
    @Volatile var closed = false
    @Volatile var inCall = 0

    override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> {
        calls.add(items)
        this.options.add(options)
        inCall++
        try {
            failure?.let { throw it }
            gate?.await(10, TimeUnit.SECONDS)
            return items.map { FloatArray(returnedLength ?: dimension) { 0.5f } }
        } finally {
            inCall--
        }
    }

    override fun close() {
        closed = true
    }
}

/** Creates [FakeEmbeddingEngine]s; fails on GPU when asked, and remembers every request. */
class FakeEmbeddingFactory(
    private val dimension: Int = 4,
    private val gate: CountDownLatch? = null,
    private val failOnGpu: Boolean = false,
    private val failure: Throwable? = null,
    private val returnedLength: Int? = null,
    /** Blocks creation this long (a slow native load). */
    private val createDelayMs: Long = 0
) : (EmbeddingEngineRequest) -> EmbeddingModelEngine {
    val requests = CopyOnWriteArrayList<EmbeddingEngineRequest>()
    val engines = CopyOnWriteArrayList<FakeEmbeddingEngine>()

    override fun invoke(request: EmbeddingEngineRequest): EmbeddingModelEngine {
        requests.add(request)
        if (createDelayMs > 0) Thread.sleep(createDelayMs)
        if (failOnGpu && request.backend.equals("GPU", ignoreCase = true)) throw IllegalStateException("GPU unavailable")
        failure?.let { throw it }
        // The readiness check runs before the gate matters: only calls after load wait.
        return FakeEmbeddingEngine(dimension, gate = null, returnedLength = returnedLength).also {
            engines.add(it)
        }.let { if (gate == null) it else GatedAfterPing(it, gate) }
    }

    /** Lets the first call (the readiness check) through, then blocks later calls on [gate]. */
    private class GatedAfterPing(private val inner: FakeEmbeddingEngine, private val gate: CountDownLatch) : EmbeddingModelEngine {
        @Volatile private var pinged = false
        override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> {
            if (pinged) gate.await(10, TimeUnit.SECONDS) else pinged = true
            return inner.embed(items, options)
        }
        override fun close() = inner.close()
    }
}

/** An in-memory registry store. */
class MemoryRegistryStore(var stored: List<ModelEntry> = emptyList(), override var legacyMigrated: Boolean = false) : ModelRegistryStore {
    var writes = 0
    override fun read(): List<ModelEntry> = stored
    override fun write(entries: List<ModelEntry>) { stored = entries; writes++ }
}

fun chatEntry(id: String = "chat", path: String = "/models/$id.litertlm", size: Long = 600L * 1024 * 1024, keep: Boolean = false) =
    ModelEntry(id = id, kind = EntryKind.CHAT, path = path, sizeBytes = size, backend = "CPU", keepLoaded = keep)

fun embeddingEntry(id: String = "embed", path: String = "/models/$id.litertlm", size: Long = 484_622_336L, dimension: Int = 4, keep: Boolean = false) =
    ModelEntry(id = id, kind = EntryKind.EMBEDDING, path = path, sizeBytes = size, dimension = dimension, backend = "CPU", keepLoaded = keep)
