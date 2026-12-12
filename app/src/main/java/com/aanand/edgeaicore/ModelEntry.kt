package com.aanand.edgeaicore

/** What a model does: answers chat requests or computes embeddings. Follows [ModelKind] (`LLM` is `CHAT`). */
enum class EntryKind {
    CHAT, EMBEDDING;

    companion object {
        /** The entry kind of a file the app can serve; null for a kind it cannot ([ModelKind.UNKNOWN]). */
        fun of(kind: ModelKind): EntryKind? = when (kind) {
            ModelKind.LLM -> CHAT
            ModelKind.EMBEDDING -> EMBEDDING
            ModelKind.UNKNOWN -> null
        }
    }
}

/** Where a model stands: not in memory, being loaded, serving, or failed to load (see [ModelEntry.failureReason]). */
enum class EntryState { UNLOADED, LOADING, READY, FAILED }

/** The input modes a model accepts. */
data class InputModes(val text: Boolean = true, val image: Boolean = false, val audio: Boolean = false)

/**
 * One added model file. Plain data; [ModelRegistry] keeps the list and the service loads what [keepLoaded] names.
 *
 * @property id the file name without `.litertlm`, `.bin` or `.tflite` ([LoadedModel.idFromPath]); unique in the registry
 * @property path the copied file's absolute path
 * @property sizeBytes the file's size when it was added
 * @property inputs what the file accepts (from its metadata, not from the encoders created)
 * @property dimension the vector length of an embedding model; null for a chat model
 * @property backend the backend chosen for this model (`CPU`, `GPU` or `NPU`)
 * @property keepLoaded whether the service loads it on start and while it runs
 * @property state where it stands now; never stored as LOADING or READY (a restart loads again)
 * @property failureReason why the last load failed, in plain words; null unless [state] is FAILED
 * @property refusedFreeBytes with [refusedNeededBytes]: when the last load was refused because memory is short, the free memory
 *   then and the memory the model is expected to need, in bytes (runtime facts like [state]; null otherwise)
 * @property activeBackend the backend a READY model runs on (it differs from [backend] after a GPU to CPU fallback); a runtime fact like
 *   [state], null unless READY
 * @property maxNumTokens the requested context size of a chat model; null keeps the model's default
 * @property speculative the stored speculative decoding setting of a chat model ([SpeculativeDecodingOption.fromStored])
 * @property visionBackend the stored vision encoder backend option of a chat model
 * @property audioBackend the stored audio encoder backend option of a chat model
 */
data class ModelEntry(
    val id: String,
    val kind: EntryKind,
    val path: String,
    val sizeBytes: Long,
    val inputs: InputModes = InputModes(),
    val dimension: Int? = null,
    val backend: String = DEFAULT_BACKEND,
    val keepLoaded: Boolean = false,
    val state: EntryState = EntryState.UNLOADED,
    val failureReason: String? = null,
    val refusedFreeBytes: Long? = null,
    val refusedNeededBytes: Long? = null,
    val activeBackend: String? = null,
    val maxNumTokens: Int? = null,
    val speculative: String? = null,
    val visionBackend: String? = null,
    val audioBackend: String? = null
) {
    companion object {
        const val DEFAULT_BACKEND = "GPU"
    }
}

/**
 * Deletes the app's copy of this model's file, only when it lies inside [filesDir] (a file anywhere else is never touched).
 * Call it after the entry was removed from the registry, which needs the model unloaded first.
 * @return true when the file is gone afterwards
 */
fun ModelEntry.deleteOwnCopy(filesDir: java.io.File): Boolean {
    val file = java.io.File(path)
    if (!file.exists()) return true
    if (!file.canonicalFile.startsWith(filesDir.canonicalFile)) return false
    return file.delete()
}
