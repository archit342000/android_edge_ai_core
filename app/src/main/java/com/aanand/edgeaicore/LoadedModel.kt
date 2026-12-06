package com.aanand.edgeaicore

/**
 * What `GET /v1/models` reports about the model that is loaded, captured once when the engine is created so the id,
 * the context and the capabilities of one response can never come from two different loads.
 *
 * @property id the model file's name without its extension (never the directory)
 * @property createdSeconds when the model was loaded, in epoch seconds
 * @property contextLength the effective context in tokens: the requested size after the clamp to the model's maximum,
 *   else the model's declared maximum, else null when neither is known
 * @property capabilities the model file's metadata
 * @property vision true when a usable image encoder was created (what a request is accepted for, not the metadata)
 * @property audio true when a usable audio encoder was created
 */
data class LoadedModel(
    val id: String,
    val createdSeconds: Long,
    val contextLength: Int?,
    val capabilities: ModelCapabilities,
    val vision: Boolean,
    val audio: Boolean
) {
    companion object {
        /** File extensions dropped from a model file's name to make its id. */
        private val EXTENSIONS = listOf(".litertlm", ".bin", ".tflite")

        /** The model id for [modelPath]: the file name without a trailing known extension; the full name if nothing else would be left. */
        fun idFromPath(modelPath: String): String {
            val name = modelPath.substringAfterLast('/').substringAfterLast('\\')
            val extension = EXTENSIONS.firstOrNull { name.endsWith(it) }
            val stem = if (extension != null) name.removeSuffix(extension) else name
            return stem.ifEmpty { name }
        }

        /** The effective context: the clamped request, else the declared maximum, else null (unknown). */
        fun contextLengthOf(effectiveTokens: Int?, capabilities: ModelCapabilities): Int? =
            effectiveTokens?.takeIf { it > 0 } ?: declaredMaxOf(capabilities)

        /** The maximum context the model file declares, or null when it declares none. */
        fun declaredMaxOf(capabilities: ModelCapabilities): Int? = capabilities.maxContextTokens.takeIf { it > 0 }
    }
}
