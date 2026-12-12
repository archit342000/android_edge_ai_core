package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData

/** What to compute: vectors normalised to length 1 by default, optionally cut to [outputSize] values. */
data class EmbeddingRequestOptions(
    val normalize: Boolean = true,
    val outputSize: Int? = null,
    /** The vision tokens each image costs; null leaves the engine's own cost. Set for the frames of a video. */
    val visionTokensPerImage: Int? = null
)

/** The library's options for a call. */
internal fun nativeOptions(options: EmbeddingRequestOptions) = EmbeddingOptions(
    normalize = options.normalize,
    outputSize = options.outputSize,
    visionTokensPerImage = options.visionTokensPerImage
)

/**
 * The part of the LiteRT-LM `EmbeddingEngine` that [EmbeddingModelManager] uses, so the manager can be tested with a fake
 * (in the style of [LlmEngine]). Blocking native calls: run them off the main thread.
 */
interface EmbeddingModelEngine : AutoCloseable {
    /** One vector per item, in order. Items are text. */
    fun embed(items: List<String>, options: EmbeddingRequestOptions = EmbeddingRequestOptions()): List<FloatArray>

    /**
     * One vector per item, in order; an item is its parts (text, image, audio) in order, embedded together as one input.
     * The default serves text-only items through [embed] (one call for all of them) and refuses anything else, so an engine
     * that only does text needs nothing more.
     */
    fun embedParts(items: List<List<InputData>>, options: EmbeddingRequestOptions = EmbeddingRequestOptions()): List<FloatArray> {
        val texts = items.map { parts -> (parts.singleOrNull() as? InputData.Text)?.text }
        if (texts.any { it == null }) throw UnsupportedOperationException("This engine embeds text only")
        return embed(texts.filterNotNull(), options)
    }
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
    override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> =
        embedParts(items.map { listOf<InputData>(InputData.Text(it)) }, options)

    override fun embedParts(items: List<List<InputData>>, options: EmbeddingRequestOptions): List<FloatArray> {
        val native = nativeOptions(options)
        return refusingBadInput {
            if (items.size == 1) listOf(engine.computeEmbedding(items[0], native).embedding)
            else engine.computeEmbeddingBatch(items, native).map { it.embedding }
        }
    }

    override fun close() = engine.close()
}

/**
 * True when [failure] is the native library refusing a text that is longer than the model's signature allows, which it
 * reports as an INVALID_ARGUMENT status "Input sequence length (n) exceeds maximum supported signature length (m)" (observed
 * with LiteRT-LM 0.19.1 and EmbeddingGemma 2: m is 1024 with the default `maxInputLength`). The one place that decides it.
 */
internal fun tooLong(failure: Throwable): Boolean = causeMentions(failure, TOO_LONG_NATIVE_TEXT)

/**
 * True when [failure] is the native library failing to decode an image ("Failed to decode image. Reason: unknown image
 * type", an INVALID_ARGUMENT status; its stb decoder reads PNG and JPEG but not WebP) or an audio item ("Failed to
 * initialize miniaudio decoder, error code: -10", an UNKNOWN status), observed with LiteRT-LM 0.19.1 and EmbeddingGemma 2.
 */
internal fun undecodableMedia(failure: Throwable): Boolean =
    causeMentions(failure, UNDECODABLE_IMAGE_NATIVE_TEXT) || causeMentions(failure, UNDECODABLE_AUDIO_NATIVE_TEXT)

private fun causeMentions(failure: Throwable, text: String): Boolean =
    generateSequence(failure) { it.cause?.takeIf { cause -> cause !== it } }.take(8).any { it.message?.contains(text) == true }

/** Runs [call]; a native too-long failure leaves as [EmbeddingInputTooLongException], any other failure unchanged. */
internal fun <T> refusingTooLong(call: () -> T): T = try {
    call()
} catch (e: Exception) {
    if (tooLong(e)) throw EmbeddingInputTooLongException(e)
    throw e
}

/**
 * Runs [call]; a native too-long failure leaves as [EmbeddingInputTooLongException], a native failure to decode an image or
 * audio item as [EmbeddingMediaUndecodableException], any other failure unchanged.
 */
internal fun <T> refusingBadInput(call: () -> T): T = try {
    refusingTooLong(call)
} catch (e: EmbeddingInputTooLongException) {
    throw e
} catch (e: Exception) {
    if (undecodableMedia(e)) throw EmbeddingMediaUndecodableException(e)
    throw e
}

/** The part of the native decode-failure messages that does not change with the input. */
internal const val UNDECODABLE_IMAGE_NATIVE_TEXT = "Failed to decode image"
internal const val UNDECODABLE_AUDIO_NATIVE_TEXT = "Failed to initialize miniaudio decoder"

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
