package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * An embedding engine for route tests: a deterministic, text-dependent vector of [dimension] values that honours
 * [EmbeddingRequestOptions] the way the library is documented to (cut to `outputSize`, then L2-normalise when asked).
 * It can fail, block on a [gate] after the readiness check, and records every call.
 */
class ShapedEmbeddingEngine(
    private val dimension: Int = 8,
    private val gate: CountDownLatch? = null,
    private val failure: (List<String>) -> Throwable? = { null }
) : EmbeddingModelEngine {
    val calls = CopyOnWriteArrayList<List<String>>()
    val options = CopyOnWriteArrayList<EmbeddingRequestOptions>()
    /** The items of every call that carried media, as the engine received them (text-only calls are in [calls]). */
    val partCalls = CopyOnWriteArrayList<List<List<InputData>>>()
    /** The options of every call in [partCalls], in the same order. */
    val partOptions = CopyOnWriteArrayList<EmbeddingRequestOptions>()
    @Volatile private var pinged = false

    /** Text-only items go through [embed] as one call; an item with media gets a vector seeded from its bytes. */
    override fun embedParts(items: List<List<InputData>>, options: EmbeddingRequestOptions): List<FloatArray> {
        if (items.all { it.size == 1 && it[0] is InputData.Text }) return embed(items.map { (it[0] as InputData.Text).text }, options)
        partCalls.add(items)
        partOptions.add(options)
        failure(items.map { "media" })?.let { throw it }
        return items.map { parts -> vectorOf(parts.joinToString("|") { describe(it) }, options) }
    }

    private fun describe(part: InputData): String = when (part) {
        is InputData.Text -> "t:" + part.text
        is InputData.Image -> "i:" + part.bytes.contentHashCode()
        is InputData.Audio -> "a:" + part.bytes.contentHashCode()
        else -> "?"
    }

    override fun embed(items: List<String>, options: EmbeddingRequestOptions): List<FloatArray> {
        if (!pinged) {
            pinged = true
        } else {
            calls.add(items)
            this.options.add(options)
            failure(items)?.let { throw it }
            gate?.await(10, TimeUnit.SECONDS)
        }
        return items.map { vectorOf(it, options) }
    }

    private fun vectorOf(text: String, options: EmbeddingRequestOptions): FloatArray {
        val random = java.util.Random(text.hashCode().toLong())
        var vector = FloatArray(dimension) { random.nextFloat() * 2f - 1f }
        options.outputSize?.let { vector = vector.copyOf(it) }
        if (options.normalize) {
            val norm = sqrt(vector.fold(0.0) { sum, v -> sum + v.toDouble() * v })
            vector = FloatArray(vector.size) { (vector[it] / norm).toFloat() }
        }
        return vector
    }

    override fun close() = Unit
}
