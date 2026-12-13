package com.aanand.edgeaicore

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** Adding a file whose id is already in the registry: refused, and the existing entry is unchanged. */
class DuplicateModelException(val id: String) : Exception("A model named \"$id\" is already added")

/** Removing a model that is not unloaded: unload it first. */
class ModelInUseException(val id: String) : Exception("The model \"$id\" must be unloaded before it is removed")

/** No entry has this id. */
class UnknownModelException(val id: String) : Exception("No model named \"$id\"")

/** Where the registry keeps its entries; the production one is [PrefsModelRegistryStore], tests use a map. */
interface ModelRegistryStore {
    fun read(): List<ModelEntry>
    fun write(entries: List<ModelEntry>)

    /** Whether the one-time migration of the 3.0.0 saved model has run. */
    var legacyMigrated: Boolean
}

/** The single model 3.0.0 saved in the service's prefs (`saved_model_path` and its sibling keys). */
data class LegacySavedModel(
    val path: String, val backend: String?, val maxNumTokens: Int, val speculative: String?, val vision: String?, val audio: String?
)

/**
 * The list of models the app holds. Thread-safe; every change is persisted at once through the [store]. The `state` and
 * `failureReason` of an entry are runtime facts: they are not stored, and a registry that is read again starts with every
 * entry [EntryState.UNLOADED] (the service loads the keep-loaded set again on start).
 */
class ModelRegistry(private val store: ModelRegistryStore) {
    private val lock = Any()
    private var list: List<ModelEntry> = store.read().map { it.runtimeCleared() }
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(List<ModelEntry>) -> Unit>()

    /** A copy of the entries, in the order they were added. */
    fun snapshot(): List<ModelEntry> = synchronized(lock) { list }

    fun get(id: String): ModelEntry? = synchronized(lock) { list.firstOrNull { it.id == id } }

    /** The entries the service loads on start. */
    fun keepLoaded(): List<ModelEntry> = snapshot().filter { it.keepLoaded }

    /** Called with the new snapshot after every change, on the changing thread. */
    fun addListener(listener: (List<ModelEntry>) -> Unit) { listeners.add(listener) }
    fun removeListener(listener: (List<ModelEntry>) -> Unit) { listeners.remove(listener) }

    /** @throws DuplicateModelException when an entry has this id (nothing changes). */
    fun add(entry: ModelEntry) {
        change { current ->
            if (current.any { it.id == entry.id }) throw DuplicateModelException(entry.id)
            current + entry
        }
    }

    /** Replaces the entry with this id or adds it; for the Server tab's one-model list, never for a new file. */
    fun upsert(entry: ModelEntry) {
        change { current -> if (current.any { it.id == entry.id }) current.map { if (it.id == entry.id) entry else it } else current + entry }
    }

    /**
     * Removes an entry that is [EntryState.UNLOADED] or [EntryState.FAILED] and returns it, so the caller can delete its file.
     * @throws ModelInUseException while it is loading or ready
     */
    fun remove(id: String): ModelEntry {
        var removed: ModelEntry? = null
        change { current ->
            val entry = current.firstOrNull { it.id == id } ?: throw UnknownModelException(id)
            if (entry.state == EntryState.LOADING || entry.state == EntryState.READY) throw ModelInUseException(id)
            removed = entry
            current - entry
        }
        return checkNotNull(removed)
    }

    /** Sets the runtime state; [reason] is kept only for [EntryState.FAILED]. */
    fun setState(id: String, state: EntryState, reason: String? = null) {
        update(id, persist = false) {
            it.copy(
                state = state, failureReason = reason.takeIf { _ -> state == EntryState.FAILED },
                refusedFreeBytes = null, refusedNeededBytes = null, activeBackend = null
            )
        }
    }

    /** A load refused because memory is short: [EntryState.FAILED] with the reason and both figures, in bytes. */
    fun setRefused(id: String, reason: String, freeBytes: Long, neededBytes: Long) {
        update(id, persist = false) {
            it.copy(
                state = EntryState.FAILED, failureReason = reason, refusedFreeBytes = freeBytes, refusedNeededBytes = neededBytes, activeBackend = null
            )
        }
    }

    /** The backend a READY model runs on; [setState] clears it, so it is set after READY. */
    fun setActiveBackend(id: String, backend: String?) = update(id, persist = false) { it.copy(activeBackend = backend) }

    fun setKeepLoaded(id: String, keepLoaded: Boolean) = update(id) { it.copy(keepLoaded = keepLoaded) }

    /** @throws UnknownModelException when there is no such entry */
    fun update(id: String, persist: Boolean = true, transform: (ModelEntry) -> ModelEntry) {
        change(persist) { current ->
            if (current.none { it.id == id }) throw UnknownModelException(id)
            current.map { if (it.id == id) transform(it).copy(id = id) else it }
        }
    }

    /**
     * The one-time migration: 3.0.0's single saved model becomes one chat entry with `keepLoaded = true`. Runs once, whatever
     * the outcome; a [legacy] model whose id is already an entry is not added twice.
     *
     * @param describe turns the saved model into an entry (reads the file's size and metadata); null when it cannot
     * @return the entry that was added, or null
     */
    fun migrateLegacy(legacy: LegacySavedModel?, describe: (LegacySavedModel) -> ModelEntry?): ModelEntry? {
        synchronized(lock) {
            if (store.legacyMigrated) return null
            val entry = legacy?.let(describe)?.copy(keepLoaded = true)
            if (entry != null && list.none { it.id == entry.id }) {
                list = list + entry
                persist()
            }
            store.legacyMigrated = true
            if (entry != null) notifyListeners(list)
            return entry
        }
    }

    /** [persist] is false for a runtime state change: states are not stored, so nothing is written. */
    private fun change(persist: Boolean = true, transform: (List<ModelEntry>) -> List<ModelEntry>) {
        val after = synchronized(lock) {
            list = transform(list)
            if (persist) persist()
            list
        }
        notifyListeners(after)
    }

    private fun persist() = store.write(list.map { it.runtimeCleared() })

    private fun notifyListeners(snapshot: List<ModelEntry>) = listeners.forEach { it(snapshot) }

    /** Every entry back to UNLOADED (a stop: nothing is loaded afterwards). */
    fun resetStates() {
        change(persist = false) { current -> current.map { it.runtimeCleared() } }
    }

    companion object {
        @Volatile private var instance: ModelRegistry? = null

        /** The app's one registry: the service and the screens share it, so their views of the list never differ. */
        fun getInstance(context: Context): ModelRegistry =
            instance ?: synchronized(this) {
                instance ?: ModelRegistry(PrefsModelRegistryStore(context)).also { instance = it }
            }

        private fun ModelEntry.runtimeCleared() =
            copy(state = EntryState.UNLOADED, failureReason = null, refusedFreeBytes = null, refusedNeededBytes = null, activeBackend = null)

        /** The entry of a model file: id from the name, kind and inputs from [capabilities]; null for a kind the app cannot serve. */
        fun entryFor(path: String, sizeBytes: Long, capabilities: ModelCapabilities, backend: String): ModelEntry? {
            val kind = EntryKind.of(capabilities.kind) ?: return null
            return ModelEntry(
                id = LoadedModel.idFromPath(path), kind = kind, path = path, sizeBytes = sizeBytes,
                inputs = InputModes(capabilities.supportsText, capabilities.supportsVision, capabilities.supportsAudio),
                dimension = capabilities.embeddingDimension, backend = backend
            )
        }
    }
}

/** Keeps the entries as JSON in the prefs file [PREFS_NAME]. */
class PrefsModelRegistryStore(context: Context) : ModelRegistryStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    override fun read(): List<ModelEntry> {
        val json = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return try {
            gson.fromJson<List<ModelEntry>>(json, object : TypeToken<List<ModelEntry>>() {}.type) ?: emptyList()
        } catch (e: com.google.gson.JsonParseException) {
            android.util.Log.e(TAG, "The model list could not be read; starting with none", e)
            emptyList()
        }
    }

    override fun write(entries: List<ModelEntry>) {
        prefs.edit().putString(KEY_ENTRIES, gson.toJson(entries)).commit()
    }

    override var legacyMigrated: Boolean
        get() = prefs.getBoolean(KEY_MIGRATED, false)
        set(value) { prefs.edit().putBoolean(KEY_MIGRATED, value).commit() }

    companion object {
        private const val TAG = "ModelRegistry"
        const val PREFS_NAME = "edge_ai_core_models"
        private const val KEY_ENTRIES = "entries"
        private const val KEY_MIGRATED = "legacy_migrated"
    }
}
