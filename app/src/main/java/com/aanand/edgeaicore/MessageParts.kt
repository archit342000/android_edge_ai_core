package com.aanand.edgeaicore

import java.util.Base64

/** Which media parts a request's messages carry, to reject input a model cannot take, and the shared rules for media payloads. */
object MessageParts {
    const val TYPE_TEXT = "text"
    const val TYPE_IMAGE = "image_url"

    /** The video part of an embeddings item: a base64 data URL of an MP4. Not a chat part. */
    const val TYPE_VIDEO = "video_url"

    /** OpenAI's audio part: `input_audio` with base64 `data` and a `format`. */
    const val TYPE_AUDIO = "input_audio"

    /** The audio part 3.0.0 accepted; removed in 4.0.0, now a 400 in chat and an unknown part type for embeddings. */
    const val TYPE_AUDIO_URL_REMOVED = "audio_url"

    val AUDIO_FORMATS = listOf("wav", "mp3")

    /** The most decoded media (image and audio) one request may carry in the places that apply the cap. */
    const val MAX_MEDIA_BYTES = 32L * 1024 * 1024

    fun hasImage(messages: List<ChatMessage>): Boolean = hasPart(messages, TYPE_IMAGE)
    fun hasAudio(messages: List<ChatMessage>): Boolean = hasPart(messages, TYPE_AUDIO)
    fun hasRemovedAudioUrl(messages: List<ChatMessage>): Boolean = hasPart(messages, TYPE_AUDIO_URL_REMOVED)

    /**
     * What [base64] decodes to at most, in bytes, from its length alone (no decoding): 3 bytes per 4 characters less the
     * trailing `=` padding. A Long, so a sum of parts cannot wrap.
     */
    fun decodedSizeBound(base64: String): Long {
        val padding = base64.takeLastWhile { it == '=' }.length.coerceAtMost(2)
        return ((base64.length / 4) * 3L - padding).coerceAtLeast(0L)
    }

    /**
     * Decodes strictly: the length is a multiple of 4 with `=` padding (`java.util.Base64` alone accepts an unpadded tail)
     * and only the standard alphabet. Null when [base64] is empty or malformed. `java.util.Base64`, not `android.util.Base64`,
     * which is null in unit tests.
     */
    fun decodeBase64(base64: String): ByteArray? {
        if (base64.isEmpty() || base64.length % 4 != 0) return null
        return try {
            Base64.getDecoder().decode(base64).takeIf { it.isNotEmpty() }
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** The parts of every message that have the given `type`, as objects. */
    fun parts(messages: List<ChatMessage>, type: String): List<com.google.gson.JsonObject> =
        messages.flatMap { message ->
            val content = message.content
            if (content != null && content.isJsonArray) {
                content.asJsonArray.filter { it.isJsonObject && typeOf(it.asJsonObject) == type }.map { it.asJsonObject }
            } else emptyList()
        }

    private fun typeOf(part: com.google.gson.JsonObject): String? =
        part.get("type")?.takeIf { t -> t.isJsonPrimitive }?.asString

    private fun hasPart(messages: List<ChatMessage>, type: String): Boolean = parts(messages, type).isNotEmpty()
}
