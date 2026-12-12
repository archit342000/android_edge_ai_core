package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData

/** What to compute: vectors normalised to length 1 by default, optionally cut to [outputSize] values. */
data class EmbeddingRequestOptions(val normalize: Boolean = true, val outputSize: Int? = null)

/**
 * The part of the LiteRT-LM `EmbeddingEngine` that [EmbeddingModelManager] uses, so the manager can be tested with a fake
 * (in the style of [LlmEngine]). Blocking native calls: run them off the main thread.
 */
interface EmbeddingModelEngine : AutoCloseable {
    /** One vector per item, in order. Items are text; vision and audio embeddings are not served. */
    fun embed(items: List<String>, options: EmbeddingRequestOptions = EmbeddingRequestOptions()): List<FloatArray>
}

/** How an embedding engine is created; the vision and audio backends are set only for a model that has those inputs. */
data class EmbeddingEngineRequest(
    val modelPath: String,
    val backend: String,
    val vision: Boolean,
    val audio: Boolean,
    val cacheDir: String?
)

/** Production adapter over [EmbeddingEngine]. */
class LiteRtEmbeddingModelEngine(private val engine: EmbeddingEngine) : EmbeddingModelEngine {
    override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> {
        val native = EmbeddingOptions(normalize = options.normalize, outputSize = options.outputSize)
        return refusingTooLong {
            if (items.size == 1) listOf(engine.computeEmbedding(listOf<InputData>(InputData.Text(items[0])), native).embedding)
            else engine.computeEmbeddingBatch(items.map { listOf<InputData>(InputData.Text(it)) }, native).map { it.embedding }
        }
    }

    override fun close() = engine.close()
}

/**
 * True when [failure] is the native library refusing a text that is longer than the model's signature allows, which it
 * reports as an INVALID_ARGUMENT status "Input sequence length (n) exceeds maximum supported signature length (m)" (observed
 * with LiteRT-LM 0.19.1 and EmbeddingGemma 2: m is 1024 with the default `maxInputLength`). The one place that decides it.
 */
internal fun tooLong(failure: Throwable): Boolean =
    generateSequence(failure) { it.cause?.takeIf { cause -> cause !== it } }.take(8).any { it.message?.contains(TOO_LONG_NATIVE_TEXT) == true }

/** Runs [call]; a native too-long failure leaves as [EmbeddingInputTooLongException], any other failure unchanged. */
internal fun <T> refusingTooLong(call: () -> T): T = try {
    call()
} catch (e: Exception) {
    if (tooLong(e)) throw EmbeddingInputTooLongException(e)
    throw e
}

/** The part of the native too-long message that does not change with the lengths. */
internal const val TOO_LONG_NATIVE_TEXT = "exceeds maximum supported signature length"

/** Default factory: builds and initialises a real embedding engine (loads the native library and the model). */
fun createLiteRtEmbeddingEngine(request: EmbeddingEngineRequest): EmbeddingModelEngine {
    val main = when (request.backend.uppercase()) {
        BackendFallbackPolicy.CPU -> Backend.CPU()
        "NPU" -> Backend.NPU(nativeLibraryDir = "")
        else -> Backend.GPU()
    }
    val config = EmbeddingEngineConfig(
        modelPath = request.modelPath,
        backend = main,
        visionBackend = if (request.vision) main else null,
        audioBackend = if (request.audio) main else null,
        cacheDir = request.cacheDir
    )
    val engine = EmbeddingEngine(config)
    engine.initialize()
    return LiteRtEmbeddingModelEngine(engine)
}
