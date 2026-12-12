package com.aanand.edgeaicore

import com.google.ai.edge.litertlm.InputData
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.math.BigInteger

/** A request that passed [EmbeddingRequestValidator]: what to embed and how to answer. */
data class EmbeddingJob(
    /** One entry per `input` item, in order: the item's parts as the engine takes them (a plain string is one text part). */
    val items: List<List<InputData>>,
    val base64: Boolean,
    /** The requested vector length; null when the request did not ask for one. */
    val dimensions: Int?,
    /** The video parts: each one's bytes and where its empty image placeholder sits in [items]. */
    val videos: List<VideoPart> = emptyList()
)

/** One `video_url` part of a request: the MP4 bytes, and the item and the position in it where [EmbeddingJob.items] holds a placeholder. */
class VideoPart(val item: Int, val position: Int, val bytes: ByteArray)

/** Checks the body of an embeddings request before any engine call. Every refusal is a fixed message, never the input. */
object EmbeddingRequestValidator {
    const val MAX_INPUTS = 64

    /** The most content parts one item may hold. */
    const val MAX_PARTS = 16
    const val PARAM_INPUT = "input"
    const val PARAM_ENCODING_FORMAT = "encoding_format"
    const val PARAM_DIMENSIONS = "dimensions"
    const val FORMAT_FLOAT = "float"
    const val FORMAT_BASE64 = "base64"

    const val MESSAGE_INPUT_REQUIRED = "input is required"
    const val MESSAGE_INPUT_SHAPE =
        "input must be a string or an array of 1 to $MAX_INPUTS items, each a string or an array of 1 to $MAX_PARTS content parts"
    const val MESSAGE_PART_TYPE = "input part type must be text, image_url, input_audio or video_url"
    const val MESSAGE_PART_TEXT = "text must be a non-empty string"
    const val MESSAGE_PART_IMAGE = "image_url must be an object with a base64 data URL of image/png, image/jpeg or image/webp"
    const val MESSAGE_PART_VIDEO = "video_url must be an object with a base64 data URL of video/mp4"
    const val MESSAGE_TOO_MANY_VIDEOS = "Input holds more than ${VideoSampling.MAX_VIDEOS_PER_REQUEST} videos"
    const val MESSAGE_PART_AUDIO = "input_audio needs base64 data and a format of wav or mp3"
    const val MESSAGE_MALFORMED_BASE64 = "input contains malformed base64"
    const val MESSAGE_MEDIA_TOO_LARGE = "Input media too large"
    const val MESSAGE_INPUT_EMPTY = "input must not contain an empty string"
    const val MESSAGE_TOKEN_ARRAYS = "Token arrays are not supported"
    const val MESSAGE_ENCODING_FORMAT = "encoding_format must be float or base64"
    const val MESSAGE_DIMENSIONS_TYPE = "dimensions must be an integer"

    /** The result of [validate]: a [job] to run, or the [error] to send (400, with `param` set). */
    class Outcome private constructor(val job: EmbeddingJob?, val error: ErrorDetail?) {
        companion object {
            fun ok(job: EmbeddingJob) = Outcome(job, null)
            fun refused(error: ErrorDetail) = Outcome(null, error)
        }
    }

    /**
     * Checks run in this order, each finishing for the whole request before the next: the shape of `input` and of every
     * part; the input modes the model takes ([inputs]); the media size cap; the payloads (fields, then decoding);
     * `encoding_format`; `dimensions`.
     *
     * @param fullDimension the vector length of the model that will serve the request; null when it is not known
     * @param inputs what the model's entry takes; a part of another kind is `unsupported_input`
     * @param maxMediaBytes the most decoded media the request may carry; tests lower it
     */
    fun validate(
        request: EmbeddingRequest,
        fullDimension: Int?,
        inputs: InputModes = InputModes(),
        maxMediaBytes: Long = MessageParts.MAX_MEDIA_BYTES
    ): Outcome {
        val shape = shape(request.input) ?: return Outcome.refused(refusal(MESSAGE_INPUT_REQUIRED, PARAM_INPUT))
        val rawItems = shape.items ?: return Outcome.refused(refusal(shape.error ?: MESSAGE_INPUT_SHAPE, PARAM_INPUT))

        val partTypes = rawItems.flatMap { it.parts.orEmpty() }.map { typeOf(it) }
        if (MessageParts.TYPE_IMAGE in partTypes && !inputs.image) {
            return Outcome.refused(ErrorDetail.IMAGE_UNSUPPORTED.copy(param = PARAM_INPUT))
        }
        if (MessageParts.TYPE_AUDIO in partTypes && !inputs.audio) {
            return Outcome.refused(ErrorDetail.AUDIO_UNSUPPORTED.copy(param = PARAM_INPUT))
        }
        if (MessageParts.TYPE_VIDEO in partTypes) {
            if (!inputs.image) return Outcome.refused(ErrorDetail.VIDEO_UNSUPPORTED.copy(param = PARAM_INPUT))
            // Another container (WebM, QuickTime) is a video the phone is not asked to read; no payload is looked at
            if (rawItems.flatMap { it.parts.orEmpty() }.any { isVideoOfAnotherType(it) }) {
                return Outcome.refused(ErrorDetail.VIDEO_NOT_MP4.copy(param = PARAM_INPUT))
            }
            if (partTypes.count { it == MessageParts.TYPE_VIDEO } > VideoSampling.MAX_VIDEOS_PER_REQUEST) {
                return Outcome.refused(refusal(MESSAGE_TOO_MANY_VIDEOS, PARAM_INPUT))
            }
        }
        // The cap is checked before any payload is decoded, and wins over a malformed payload in the same request
        val mediaBytes = rawItems.flatMap { it.parts.orEmpty() }.sumOf { mediaPayload(it)?.let(MessageParts::decodedSizeBound) ?: 0L }
        if (mediaBytes > maxMediaBytes) return Outcome.refused(refusal(MESSAGE_MEDIA_TOO_LARGE, PARAM_INPUT))
        val videos = mutableListOf<VideoPart>()
        val values = rawItems.mapIndexed { itemIndex, item ->
            item.text?.let { listOf<InputData>(InputData.Text(it)) }
                ?: item.parts.orEmpty().mapIndexed { position, part ->
                    if (typeOf(part) == MessageParts.TYPE_VIDEO) {
                        val bytes = videoBytes(part) ?: return Outcome.refused(partRefusal(part))
                        videos += VideoPart(itemIndex, position, bytes)
                        InputData.Image(ByteArray(0))
                    } else {
                        inputOf(part) ?: return Outcome.refused(partRefusal(part))
                    }
                }
        }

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
            // The one definition is EmbeddingDimensions (what /v1/models lists); the message lists them smallest first.
            val supported = fullDimension?.let { EmbeddingDimensions.supported(it).sorted() }.orEmpty()
            if (dimensions !in supported) {
                val message = if (supported.isEmpty()) "dimensions is not supported by this model"
                else "dimensions must be one of ${supported.joinToString(", ")}"
                return Outcome.refused(refusal(message, PARAM_DIMENSIONS))
            }
        }
        return Outcome.ok(EmbeddingJob(values, base64, dimensions, videos))
    }

    private fun refusal(message: String, param: String) = ErrorDetail.invalidRequest(message).copy(param = param)

    /** One `input` item after the shape walk: a plain [text], or its [parts] (objects with a known `type`). */
    private class RawItem(val text: String?, val parts: List<JsonObject>?)

    private class Shape(val items: List<RawItem>?, val error: String?)

    /** The items of `input`; null when the field is missing or null; otherwise [Shape] with the items or the refusal message. */
    private fun shape(input: JsonElement?): Shape? {
        if (input == null || input.isJsonNull) return null
        if (input.isJsonPrimitive && input.asJsonPrimitive.isString) {
            val text = input.asString
            return if (text.isEmpty()) Shape(null, MESSAGE_INPUT_EMPTY) else Shape(listOf(RawItem(text, null)), null)
        }
        if (!input.isJsonArray) return Shape(null, MESSAGE_INPUT_SHAPE)
        val items = input.asJsonArray.toList()
        if (items.isEmpty() || items.size > MAX_INPUTS) return Shape(null, MESSAGE_INPUT_SHAPE)
        if (items.all { it.isJsonPrimitive && it.asJsonPrimitive.isNumber } ||
            items.all { it.isJsonArray && it.asJsonArray.size() > 0 && it.asJsonArray.all { n -> n.isJsonPrimitive && n.asJsonPrimitive.isNumber } }
        ) {
            return Shape(null, MESSAGE_TOKEN_ARRAYS)
        }
        val values = items.map { item ->
            if (item.isJsonArray) {
                val elements = item.asJsonArray.toList()
                if (elements.isEmpty() || elements.size > MAX_PARTS || elements.any { !it.isJsonObject }) return Shape(null, MESSAGE_INPUT_SHAPE)
                val parts = elements.map { it.asJsonObject }
                if (parts.any { typeOf(it) !in KNOWN_TYPES }) return Shape(null, MESSAGE_PART_TYPE)
                RawItem(null, parts)
            } else {
                if (!item.isJsonPrimitive || !item.asJsonPrimitive.isString) return Shape(null, MESSAGE_INPUT_SHAPE)
                RawItem(item.asString.also { if (it.isEmpty()) return Shape(null, MESSAGE_INPUT_EMPTY) }, null)
            }
        }
        return Shape(values, null)
    }

    private val KNOWN_TYPES = setOf(MessageParts.TYPE_TEXT, MessageParts.TYPE_IMAGE, MessageParts.TYPE_AUDIO, MessageParts.TYPE_VIDEO)

    private fun typeOf(part: JsonObject): String? =
        part.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private const val VIDEO_PREFIX = "data:video/mp4;base64,"

    private fun videoUrl(part: JsonObject): String? =
        part.get(MessageParts.TYPE_VIDEO)?.takeIf { it.isJsonObject }?.asJsonObject?.stringField("url")

    /** True for a `video_url` part whose data URL names a video type other than `video/mp4` (`data:video/webm;base64,...`). */
    private fun isVideoOfAnotherType(part: JsonObject): Boolean {
        if (typeOf(part) != MessageParts.TYPE_VIDEO) return false
        val url = videoUrl(part) ?: return false
        return url.startsWith("data:video/") && !url.startsWith(VIDEO_PREFIX)
    }

    /** The decoded MP4 bytes of a `video_url` part; null when the URL is not a base64 data URL of `video/mp4` or the base64 is malformed. */
    private fun videoBytes(part: JsonObject): ByteArray? =
        videoUrl(part)?.takeIf { it.startsWith(VIDEO_PREFIX) }?.let { MessageParts.decodeBase64(it.substring(VIDEO_PREFIX.length)) }

    private val IMAGE_PREFIXES = listOf("png", "jpeg", "webp").map { "data:image/$it;base64," }

    /** The base64 text of an image or audio part, found without decoding; null when the part has none to find. */
    private fun mediaPayload(part: JsonObject): String? = when (typeOf(part)) {
        MessageParts.TYPE_IMAGE -> {
            val url = part.get(MessageParts.TYPE_IMAGE)?.takeIf { it.isJsonObject }?.asJsonObject?.stringField("url")
            if (url != null && url.startsWith("data:")) url.substringAfter(',', "") else null
        }
        MessageParts.TYPE_AUDIO -> part.get(MessageParts.TYPE_AUDIO)?.takeIf { it.isJsonObject }?.asJsonObject?.stringField("data")
        MessageParts.TYPE_VIDEO -> videoUrl(part)?.takeIf { it.startsWith("data:") }?.substringAfter(',', "")
        else -> null
    }

    private fun JsonObject.stringField(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    /** The engine input of a part whose payload is valid; null when it is not (then [partRefusal] says why). */
    private fun inputOf(part: JsonObject): InputData? = when (typeOf(part)) {
        MessageParts.TYPE_TEXT -> part.stringField("text")?.takeIf { it.isNotEmpty() }?.let { InputData.Text(it) }
        MessageParts.TYPE_IMAGE -> {
            val url = part.get(MessageParts.TYPE_IMAGE)?.takeIf { it.isJsonObject }?.asJsonObject?.stringField("url")
            val prefix = IMAGE_PREFIXES.firstOrNull { url?.startsWith(it) == true }
            if (url == null || prefix == null) null else MessageParts.decodeBase64(url.substring(prefix.length))?.let { InputData.Image(it) }
        }
        else -> {
            val audio = part.get(MessageParts.TYPE_AUDIO)?.takeIf { it.isJsonObject }?.asJsonObject
            val data = audio?.stringField("data")
            if (data == null || audio.stringField("format") !in MessageParts.AUDIO_FORMATS) null
            else MessageParts.decodeBase64(data)?.let { InputData.Audio(it) }
        }
    }

    /** Why [inputOf] refused [part]: the fields are wrong, or the payload is not base64. Never the value. */
    private fun partRefusal(part: JsonObject): ErrorDetail {
        val fields = when (typeOf(part)) {
            MessageParts.TYPE_TEXT -> MESSAGE_PART_TEXT
            MessageParts.TYPE_VIDEO -> if (videoUrl(part)?.startsWith(VIDEO_PREFIX) == true) MESSAGE_MALFORMED_BASE64 else MESSAGE_PART_VIDEO
            MessageParts.TYPE_IMAGE -> {
                val url = part.get(MessageParts.TYPE_IMAGE)?.takeIf { it.isJsonObject }?.asJsonObject?.stringField("url")
                if (IMAGE_PREFIXES.any { url?.startsWith(it) == true }) MESSAGE_MALFORMED_BASE64 else MESSAGE_PART_IMAGE
            }
            else -> {
                val audio = part.get(MessageParts.TYPE_AUDIO)?.takeIf { it.isJsonObject }?.asJsonObject
                val fieldsOk = audio?.stringField("data")?.isNotEmpty() == true && audio.stringField("format") in MessageParts.AUDIO_FORMATS
                if (fieldsOk) MESSAGE_MALFORMED_BASE64 else MESSAGE_PART_AUDIO
            }
        }
        return refusal(fields, PARAM_INPUT)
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
