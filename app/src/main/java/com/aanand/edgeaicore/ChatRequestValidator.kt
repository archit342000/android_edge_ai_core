package com.aanand.edgeaicore

/** Checks the ranges of a chat request before any generation starts. */
object ChatRequestValidator {
    const val MAX_MESSAGES = 256
    const val MAX_TEMPERATURE = 2.0
    const val MAX_PENALTY = 2.0
    const val MAX_STOP_SEQUENCES = 4
    const val MAX_STOP_LENGTH = 64
    const val MESSAGE_AUDIO_URL_REMOVED = "audio_url content parts are not supported; send an input_audio part"
    const val MESSAGE_AUDIO_PART = "input_audio must have base64 data and a format of wav or mp3"
    const val MESSAGE_AUDIO_TOO_LARGE = "Input audio too large"

    /** @return null when the request is acceptable, otherwise a fixed short message for a 400 response */
    fun validate(request: ChatCompletionRequest): String? {
        if (request.messages.isEmpty() || request.messages.size > MAX_MESSAGES) {
            return "messages must contain 1 to $MAX_MESSAGES items"
        }
        audioError(request.messages)?.let { return it }
        if (stopSequences(request.stop) == null) return "stop must be a string or up to $MAX_STOP_SEQUENCES strings of 1 to $MAX_STOP_LENGTH characters"
        request.n?.let { if (it != 1) return "n must be 1" }
        request.temperature?.let {
            if (!inRange(it, 0.0, MAX_TEMPERATURE)) return "temperature must be between 0 and $MAX_TEMPERATURE"
        }
        request.top_p?.let { if (it.isNaN() || it <= 0 || it > 1) return "top_p must be greater than 0 and at most 1" }
        request.top_k?.let { if (it < 1) return "top_k must be at least 1" }
        request.presence_penalty?.let {
            if (!inRange(it, -MAX_PENALTY, MAX_PENALTY)) return "presence_penalty must be between -$MAX_PENALTY and $MAX_PENALTY"
        }
        request.frequency_penalty?.let {
            if (!inRange(it, -MAX_PENALTY, MAX_PENALTY)) return "frequency_penalty must be between -$MAX_PENALTY and $MAX_PENALTY"
        }
        request.max_tokens?.let { if (it < 1) return "max_tokens must be at least 1" }
        request.max_completion_tokens?.let { if (it < 1) return "max_completion_tokens must be at least 1" }
        return null
    }

    /**
     * The 3.0.0 `audio_url` part is gone (a 400, 4.0.0); an `input_audio` part needs non-empty base64 `data` and a `format`
     * of wav or mp3, and the audio of one request is capped ([MessageParts.MAX_MEDIA_BYTES], checked before any decoding).
     */
    private fun audioError(messages: List<ChatMessage>): String? {
        if (MessageParts.hasRemovedAudioUrl(messages)) return MESSAGE_AUDIO_URL_REMOVED
        val audio = MessageParts.parts(messages, MessageParts.TYPE_AUDIO).map { part ->
            part.get(MessageParts.TYPE_AUDIO)?.takeIf { it.isJsonObject }?.asJsonObject
        }
        fun field(part: com.google.gson.JsonObject?, name: String) =
            part?.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        val data = audio.map { field(it, "data") }
        val shapeOk = audio.indices.all { i -> !data[i].isNullOrEmpty() && field(audio[i], "format") in MessageParts.AUDIO_FORMATS }
        if (!shapeOk) return MESSAGE_AUDIO_PART
        if (data.sumOf { MessageParts.decodedSizeBound(it!!) } > MessageParts.MAX_MEDIA_BYTES) return MESSAGE_AUDIO_TOO_LARGE
        if (data.any { MessageParts.decodeBase64(it!!) == null }) return MESSAGE_AUDIO_PART
        return null
    }

    private fun inRange(value: Double, min: Double, max: Double) = !value.isNaN() && value >= min && value <= max

    /**
     * The stop sequences of a `stop` field: empty when absent or JSON null, the list otherwise, or null when the value
     * is invalid (not a string or a list of 1 to [MAX_STOP_SEQUENCES] non-empty strings of at most [MAX_STOP_LENGTH]).
     */
    fun stopSequences(stop: com.google.gson.JsonElement?): List<String>? {
        if (stop == null || stop.isJsonNull) return emptyList()
        val values: List<com.google.gson.JsonElement> = when {
            stop.isJsonPrimitive -> listOf(stop)
            stop.isJsonArray -> stop.asJsonArray.toList()
            else -> return null
        }
        if (values.size > MAX_STOP_SEQUENCES) return null
        val result = values.map { element ->
            if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
            element.asString.also { if (it.isEmpty() || it.length > MAX_STOP_LENGTH) return null }
        }
        return result
    }
}
