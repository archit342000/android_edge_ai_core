package com.aanand.edgeaicore

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive

/**
 * The request bodies the Tests and logs tests send to the app's own server, built as an app would build them: every one names
 * the model under test. Media arrive already base64-encoded (the Android encoder stays in `TestsAndLogs`), so this is plain Kotlin.
 */
object TestRequests {
    /** The audio format the microphone recording is written in. */
    const val AUDIO_FORMAT = "wav"
    private const val IMAGE_MIME = "image/jpeg"
    private const val PNG_MIME = "image/png"

    /** A chat request with one message per prompt in [messages] (role to text), streamed. */
    fun chat(model: String, messages: List<ChatMessage>): ChatCompletionRequest = ChatCompletionRequest(model = model, messages = messages, stream = true)

    fun userText(text: String): ChatMessage = ChatMessage("user", JsonPrimitive(text))

    /** The vision test: the prompt and one `image_url` data URL part. */
    fun vision(model: String, prompt: String, imageBase64: String, mime: String = IMAGE_MIME): ChatCompletionRequest =
        chat(model, listOf(ChatMessage("user", JsonArray().apply {
            add(textPart(prompt))
            add(imagePart(imageBase64, mime))
        })))

    /** The audio test: the prompt and OpenAI's `input_audio` part. */
    fun audio(model: String, prompt: String, audioBase64: String): ChatCompletionRequest =
        chat(model, listOf(ChatMessage("user", JsonArray().apply {
            add(textPart(prompt))
            add(audioPart(audioBase64))
        })))

    /** `POST /v1/embeddings` for a text. */
    fun embedText(model: String, text: String): String = embeddings(model, JsonPrimitive(text))

    /** `POST /v1/embeddings` for one item holding an image part. */
    fun embedImage(model: String, pngBase64: String): String = embeddings(model, JsonArray().apply { add(JsonArray().apply { add(imagePart(pngBase64, PNG_MIME)) }) })

    /** `POST /v1/embeddings` for one item holding an `input_audio` part. */
    fun embedAudio(model: String, audioBase64: String): String = embeddings(model, JsonArray().apply { add(JsonArray().apply { add(audioPart(audioBase64)) }) })

    private fun embeddings(model: String, input: com.google.gson.JsonElement): String =
        JsonObject().apply {
            addProperty("model", model)
            add("input", input)
        }.toString()

    private fun textPart(text: String) = JsonObject().apply {
        addProperty("type", MessageParts.TYPE_TEXT)
        addProperty("text", text)
    }

    private fun imagePart(base64: String, mime: String) = JsonObject().apply {
        addProperty("type", MessageParts.TYPE_IMAGE)
        add(MessageParts.TYPE_IMAGE, JsonObject().apply { addProperty("url", "data:$mime;base64,$base64") })
    }

    private fun audioPart(base64: String) = JsonObject().apply {
        addProperty("type", MessageParts.TYPE_AUDIO)
        add(MessageParts.TYPE_AUDIO, JsonObject().apply {
            addProperty("data", base64)
            addProperty("format", AUDIO_FORMAT)
        })
    }
}
