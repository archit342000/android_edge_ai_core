package com.aanand.edgeaicore

import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.Locale

/** The server's answer to `/v1/models` as the List models test logs it: "gemma-4-e4b (chat), embeddinggemma-2-740m (embedding)". Plain Kotlin. */
object ModelListReading {
    /** The models of [body] as "id (kind)" in the order the server lists them, or null when it is not a model list. */
    fun parse(body: String): List<String>? {
        val root = try {
            JsonParser.parseString(body)
        } catch (e: JsonParseException) {
            return null
        }
        if (!root.isJsonObject) return null
        val data = root.asJsonObject.get("data")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        return data.map { item ->
            // An entry without an id is a damaged answer, not an empty list.
            val obj = item.takeIf { it.isJsonObject }?.asJsonObject ?: return null
            val id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
            val kind = obj.get("kind")?.takeIf { it.isJsonPrimitive }?.asString ?: ModelKindName.CHAT
            "$id ($kind)"
        }
    }

    /** The log line: [withModels] (`%1$s` the list) for a list, [none] for an empty one, [unreadable] (`%1$d` the answer's size in bytes, never its text) for anything else. */
    fun logLine(body: String, withModels: String, none: String, unreadable: String): String {
        val models = parse(body) ?: return String.format(Locale.ROOT, unreadable, body.toByteArray().size)
        return if (models.isEmpty()) none else String.format(Locale.ROOT, withModels, models.joinToString(", "))
    }
}
