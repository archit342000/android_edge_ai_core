package com.aanand.edgeaicore

import io.ktor.http.HttpStatusCode

/**
 * Chooses the model a request is served by from its `model` field, and says why when it cannot be served.
 *
 * Plain lookups, so a test can give it entries and managers without a host: [entryOf] finds a registry entry by id,
 * [chatOf] gives the chat manager the host holds for an id (null when it holds none).
 */
class ModelRouter(
    private val entryOf: (String) -> ModelEntry?,
    private val chatOf: (String) -> AiEngineManager?,
    /** The embedding manager the host holds for an id (null when it holds none). */
    private val embeddingOf: (String) -> EmbeddingModelManager? = { null }
) {
    /** The answer to a request: a model to serve it, or the error to send before anything else happens. */
    sealed interface Route {
        /** A READY chat model: [entry] describes it, [manager] holds its engine. */
        class Chat(val entry: ModelEntry, val manager: AiEngineManager) : Route

        /** A READY embedding model: [entry] describes it, [manager] holds its engine. */
        class Embedding(val entry: ModelEntry, val manager: EmbeddingModelManager) : Route

        /** The request is refused with [status] and [error]; [retryAfter] asks for `Retry-After` (a model that is loading). */
        class Refused(val status: HttpStatusCode, val error: ErrorDetail, val retryAfter: Boolean = false) : Route
    }

    /**
     * The route of a chat request naming [model], checked in this order: `model` given (400), the id known (404), the
     * kind a chat model (400), the model ready (503, with `Retry-After` while it loads; after an unload or a failure a retry
     * does not help until the user loads it). A READY entry whose engine this host does not hold counts as not loaded.
     */
    fun resolveChat(model: String?): Route =
        resolve(model, EntryKind.CHAT, chatOf) { entry, manager -> Route.Chat(entry, manager) }

    /** The route of an embeddings request naming [model]: the checks of [resolveChat] for an embedding model. */
    fun resolveEmbedding(model: String?): Route =
        resolve(model, EntryKind.EMBEDDING, embeddingOf) { entry, manager -> Route.Embedding(entry, manager) }

    private fun <M> resolve(model: String?, kind: EntryKind, heldOf: (String) -> M?, served: (ModelEntry, M) -> Route): Route {
        if (model.isNullOrEmpty()) return Route.Refused(HttpStatusCode.BadRequest, ErrorDetail.MODEL_REQUIRED)
        val entry = entryOf(model) ?: return Route.Refused(HttpStatusCode.NotFound, ErrorDetail.modelNotFound(model))
        if (entry.kind != kind) {
            return Route.Refused(HttpStatusCode.BadRequest, ErrorDetail.modelWrongKind(entry.id))
        }
        val manager = if (entry.state == EntryState.READY) heldOf(entry.id) else null
        if (manager == null) {
            return Route.Refused(
                HttpStatusCode.ServiceUnavailable,
                ErrorDetail.MODEL_NOT_LOADED.copy(param = ErrorDetail.PARAM_MODEL),
                retryAfter = entry.state == EntryState.LOADING
            )
        }
        return served(entry, manager)
    }

    companion object {
        /** A router over the models of [host]. */
        fun of(host: ModelHost) = ModelRouter(host.registry::get, host::chatManager, host::embeddingManager)

        /**
         * A router over one manager: its id is the id of the model it holds, and no model is known while it holds none.
         * For tests, and for a server over one fixed chat model.
         */
        fun single(manager: AiEngineManager) = single { manager }

        /** As [single], over the chat manager [source] gives at the time of each request. */
        fun single(source: () -> AiEngineManager) = ModelRouter(
            entryOf = { id ->
                source().loadedModel?.takeIf { it.id == id }?.let {
                    ModelEntry(id = it.id, kind = EntryKind.CHAT, path = "", sizeBytes = 0, state = EntryState.READY)
                }
            },
            chatOf = { id -> source().takeIf { it.loadedModel?.id == id } }
        )
    }
}
