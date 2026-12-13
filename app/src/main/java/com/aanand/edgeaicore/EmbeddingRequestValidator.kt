package com.aanand.edgeaicore

import com.google.gson.JsonElement
import java.math.BigInteger

/** A request that passed [EmbeddingRequestValidator]: what to embed and how to answer. */
data class EmbeddingJob(
    val texts: List<String>,
    val base64: Boolean,
    /** The requested vector length; null when the request did not ask for one. */
    val dimensions: Int?
)

/** Checks the body of an embeddings request before any engine call. Every refusal is a fixed message, never the input. */
object EmbeddingRequestValidator {
    const val MAX_INPUTS = 64
    const val PARAM_INPUT = "input"
    const val PARAM_ENCODING_FORMAT = "encoding_format"
    const val PARAM_DIMENSIONS = "dimensions"
    const val FORMAT_FLOAT = "float"
    const val FORMAT_BASE64 = "base64"

    const val MESSAGE_INPUT_REQUIRED = "input is required"
    const val MESSAGE_INPUT_SHAPE = "input must be a string or an array of 1 to $MAX_INPUTS strings"
    const val MESSAGE_INPUT_EMPTY = "input must not contain an empty string"
    const val MESSAGE_TOKEN_ARRAYS = "Token arrays are not supported"
    const val MESSAGE_ENCODING_FORMAT = "encoding_format must be float or base64"
    const val MESSAGE_DIMENSIONS_TYPE = "dimensions must be an integer"

    /** The lengths below the model's own that a request may cut to, largest first. */
    private val CUT_SIZES = listOf(512, 256, 128)

    /**
     * The vector lengths a model of [fullDimension] values serves: its own plus 512, 256 and 128 where shorter; ascending.
     * With no known dimension, none.
     */
    fun supportedDimensions(fullDimension: Int?): List<Int> {
        if (fullDimension == null) return emptyList()
        return (CUT_SIZES.filter { it < fullDimension } + fullDimension).sorted()
    }

    /** The result of [validate]: a [job] to run, or the [error] to send (400, with `param` set). */
    class Outcome private constructor(val job: EmbeddingJob?, val error: ErrorDetail?) {
        companion object {
            fun ok(job: EmbeddingJob) = Outcome(job, null)
            fun refused(error: ErrorDetail) = Outcome(null, error)
        }
    }

    /** @param fullDimension the vector length of the model that will serve the request; null when it is not known */
    fun validate(request: EmbeddingRequest, fullDimension: Int?): Outcome {
        val texts = texts(request.input) ?: return Outcome.refused(refusal(MESSAGE_INPUT_REQUIRED, PARAM_INPUT))
        val values = texts.values ?: return Outcome.refused(refusal(texts.error ?: MESSAGE_INPUT_SHAPE, PARAM_INPUT))

        val format = request.encoding_format
        val base64 = when {
            format == null || format.isJsonNull -> false
            format.isJsonPrimitive && format.asJsonPrimitive.isString && format.asString == FORMAT_FLOAT -> false
            format.isJsonPrimitive && format.asJsonPrimitive.isString && format.asString == FORMAT_BASE64 -> true
            else -> return Outcome.refused(refusal(MESSAGE_ENCODING_FORMAT, PARAM_ENCODING_FORMAT))
        }

        var dimensions: Int? = null
        val requested = request.dimensions
        if (requested != null && !requested.isJsonNull) {
            dimensions = integerOf(requested)
                ?: return Outcome.refused(refusal(MESSAGE_DIMENSIONS_TYPE, PARAM_DIMENSIONS))
            val supported = supportedDimensions(fullDimension)
            if (dimensions !in supported) {
                val message = if (supported.isEmpty()) "dimensions is not supported by this model"
                else "dimensions must be one of ${supported.joinToString(", ")}"
                return Outcome.refused(refusal(message, PARAM_DIMENSIONS))
            }
        }
        return Outcome.ok(EmbeddingJob(values, base64, dimensions))
    }

    private fun refusal(message: String, param: String) = ErrorDetail.invalidRequest(message).copy(param = param)

    private class Texts(val values: List<String>?, val error: String?)

    /** The texts of `input`; null when the field is missing or null; otherwise [Texts] with the values or the refusal message. */
    private fun texts(input: JsonElement?): Texts? {
        if (input == null || input.isJsonNull) return null
        if (input.isJsonPrimitive && input.asJsonPrimitive.isString) {
            val text = input.asString
            return if (text.isEmpty()) Texts(null, MESSAGE_INPUT_EMPTY) else Texts(listOf(text), null)
        }
        if (!input.isJsonArray) return Texts(null, MESSAGE_INPUT_SHAPE)
        val items = input.asJsonArray.toList()
        if (items.isEmpty() || items.size > MAX_INPUTS) return Texts(null, MESSAGE_INPUT_SHAPE)
        if (items.all { it.isJsonPrimitive && it.asJsonPrimitive.isNumber } ||
            items.all { it.isJsonArray && it.asJsonArray.size() > 0 && it.asJsonArray.all { n -> n.isJsonPrimitive && n.asJsonPrimitive.isNumber } }
        ) {
            return Texts(null, MESSAGE_TOKEN_ARRAYS)
        }
        val values = items.map { item ->
            if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return Texts(null, MESSAGE_INPUT_SHAPE)
            item.asString.also { if (it.isEmpty()) return Texts(null, MESSAGE_INPUT_EMPTY) }
        }
        return Texts(values, null)
    }

    /**
     * The value of a JSON integer literal that fits an Int; null for anything else: a string, a boolean, an object, a
     * number written with a fraction or an exponent (`256.0`), or one that overflows.
     */
    private fun integerOf(value: JsonElement): Int? {
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
        val text = value.asJsonPrimitive.asNumber.toString()
        if (!INTEGER.matches(text)) return null
        val parsed = BigInteger(text)
        if (parsed.bitLength() > 31) return null
        return parsed.toInt()
    }

    private val INTEGER = Regex("-?[0-9]+")
}
