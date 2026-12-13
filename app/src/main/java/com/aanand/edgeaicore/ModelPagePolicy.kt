package com.aanand.edgeaicore

/** What a fact of a model's page is called (its label, in grey). */
enum class FactLabel { KIND, APPS_ASK_FOR, SIZE, TAKES, CONTEXT_SIZE, MODEL_ALLOWS, ALSO_RUNNING, VECTOR_LENGTH }

/** What a fact says; the page puts each into words. */
sealed interface FactValue {
    data class Kind(val kind: EntryKind) : FactValue

    /** The id apps put in a request's `model`; shown in the mono face. */
    data class Id(val id: String) : FactValue
    data class Size(val bytes: Long) : FactValue
    data class Takes(val words: TakesWords) : FactValue

    /** The loaded model's context: what the Server tab showed before ([ContextPanel]). */
    data class Context(val server: ServerContext) : FactValue
    data class VectorLength(val sizes: List<Int>) : FactValue
}

data class Fact(val label: FactLabel, val value: FactValue)

/** The input modes of a model in words, from the file's metadata. */
enum class TakesWords { TEXT, TEXT_PICTURES, TEXT_SOUND, TEXT_PICTURES_SOUND }

/** The settings a model's page offers, in the order they show. */
enum class ModelSetting { BACKEND, CONTEXT_SIZE, SPECULATIVE, VISION_ENCODER, AUDIO_ENCODER }

/** What the Keep loaded row says on its second line. */
sealed interface KeepLine {
    /** Loaded: "Ready on GPU. Loads again whenever the server starts." (or, with Keep loaded off, "... Unloads when its requests finish."). */
    data class Ready(val backend: String, val keep: Boolean) : KeepLine
    data class Loading(val backend: String) : KeepLine

    /** Not loaded; [keep] says whether it loads whenever the server starts. */
    data class NotLoaded(val keep: Boolean) : KeepLine

    /** A load was refused for memory: the free memory then and the memory the model needs, in bytes. */
    data class NotEnoughMemory(val freeBytes: Long, val neededBytes: Long) : KeepLine
    data class Failed(val reason: String) : KeepLine
}

/**
 * How the Keep loaded row looks: [checked] is the switch's position, [offLook] the switched-off look of rule book 7.1 (the
 * well and a paler knob, never alpha), which the row takes while a memory refusal stands. [warning] adds the line that Android
 * may close background apps to make room (memory is tight, the load still goes ahead).
 */
data class KeepLoadedLook(val checked: Boolean, val offLook: Boolean, val line: KeepLine, val warning: Boolean = false)

/** What a model's page shows, decided in plain Kotlin; `ModelPage` puts it into views and words. */
object ModelPagePolicy {
    /** The vector lengths an embedding model gives when asked for a shorter one (Matryoshka sizes), largest first. */
    private val SHORTER_VECTORS = listOf(512, 256, 128)

    /**
     * The facts, in order: Kind, Apps ask for, Size, Takes; for the chat model the server reports on (its id is [server]'s) Context
     * size, Model allows and Also running; for an embedding model Vector length (when its dimension is known).
     */
    fun facts(entry: ModelEntry, server: ServerContext?): List<Fact> {
        val facts = mutableListOf(
            Fact(FactLabel.KIND, FactValue.Kind(entry.kind)),
            Fact(FactLabel.APPS_ASK_FOR, FactValue.Id(entry.id)),
            Fact(FactLabel.SIZE, FactValue.Size(entry.sizeBytes)),
            Fact(FactLabel.TAKES, FactValue.Takes(takes(entry))),
        )
        if (entry.kind == EntryKind.CHAT && server != null && server.modelId == entry.id) {
            facts += Fact(FactLabel.CONTEXT_SIZE, FactValue.Context(server))
            facts += Fact(FactLabel.MODEL_ALLOWS, FactValue.Context(server))
            if (server.runs?.speculative != null || server.encoders != Encoders.NONE) facts += Fact(FactLabel.ALSO_RUNNING, FactValue.Context(server))
        }
        if (entry.kind == EntryKind.EMBEDDING && entry.dimension != null) {
            facts += Fact(FactLabel.VECTOR_LENGTH, FactValue.VectorLength(vectorSizes(entry.dimension)))
        }
        return facts
    }

    /** What the file takes, from its metadata: text, pictures and sound. Video is not said until the app can embed video (AEAC-60). */
    fun takes(entry: ModelEntry): TakesWords {
        val i = entry.inputs
        return when {
            i.image && i.audio -> TakesWords.TEXT_PICTURES_SOUND
            i.image -> TakesWords.TEXT_PICTURES
            i.audio -> TakesWords.TEXT_SOUND
            else -> TakesWords.TEXT
        }
    }

    /** The model's own vector length first, then the shorter ones it gives when asked: 768 gives [768, 512, 256, 128]. */
    fun vectorSizes(dimension: Int): List<Int> = listOf(dimension) + SHORTER_VECTORS.filter { it < dimension }

    /** The settings a model of [kind] has: a chat model all five, an embedding model Backend and the two encoders. */
    fun settings(kind: EntryKind): List<ModelSetting> = when (kind) {
        EntryKind.CHAT -> ModelSetting.entries
        EntryKind.EMBEDDING -> listOf(ModelSetting.BACKEND, ModelSetting.VISION_ENCODER, ModelSetting.AUDIO_ENCODER)
    }

    /**
     * The Keep loaded row. A refusal for memory stands (the off look, the reason with both figures) only while the model still
     * cannot fit in [roomNowBytes] (what is left for models, see [MemoryPolicy.roomBytes]): once the person has unloaded another
     * model, the switch can be used again. Nothing else is unloaded to make room. [warn] (memory tight, see
     * [MemoryPolicy.warns]) shows only on a model that is not loaded.
     */
    fun keepLoaded(entry: ModelEntry, roomNowBytes: Long, warn: Boolean = false): KeepLoadedLook {
        val free = entry.refusedFreeBytes
        val needed = entry.refusedNeededBytes
        if (entry.state == EntryState.FAILED && free != null && needed != null && MemoryPolicy.neededBytes(entry) > roomNowBytes) {
            return KeepLoadedLook(checked = false, offLook = true, line = KeepLine.NotEnoughMemory(free, needed))
        }
        val line = when (entry.state) {
            EntryState.READY -> KeepLine.Ready(entry.activeBackend ?: entry.backend, entry.keepLoaded)
            EntryState.LOADING -> KeepLine.Loading(entry.backend)
            EntryState.UNLOADED -> KeepLine.NotLoaded(entry.keepLoaded)
            EntryState.FAILED -> KeepLine.Failed(entry.failureReason.orEmpty())
        }
        return KeepLoadedLook(checked = entry.keepLoaded, offLook = false, line = line, warning = warn && entry.state == EntryState.UNLOADED)
    }

    /** Whether the server runs (or is starting), so turning Keep loaded on loads the model now. */
    fun serverRuns(kind: ServerStatus): Boolean = kind == ServerStatus.READY || kind == ServerStatus.STARTING

    /** Whether the service must unload [entry] before it can be removed: it is loading or loaded. */
    fun needsUnloadBeforeRemoval(entry: ModelEntry): Boolean = entry.state == EntryState.LOADING || entry.state == EntryState.READY
}

/** The settings of 3.0.0's single Backend page, as the UI's preferences held them; a null field was never saved. */
data class LegacyUiSettings(val backend: String?, val contextSize: Int?, val speculative: String?, val vision: String?, val audio: String?) {
    val isEmpty: Boolean get() = backend == null && contextSize == null && speculative == null && vision == null && audio == null
}

/** Moves the old single set of settings onto the one model they belonged to, once. */
object ModelSettingsMigration {
    /** The 3.0.0 model: the entry of the path the UI kept, else the first chat model (one kept loaded before the others). */
    fun target(entries: List<ModelEntry>, uiPath: String?): ModelEntry? =
        entries.firstOrNull { it.path == uiPath } ?: ModelsPolicy.startEntry(entries)

    /** [entry] with each setting that was saved; a saved context size of 0 is the model's own (null). */
    fun apply(entry: ModelEntry, legacy: LegacyUiSettings): ModelEntry = entry.copy(
        backend = legacy.backend ?: entry.backend,
        maxNumTokens = if (legacy.contextSize != null) legacy.contextSize.takeIf { it > 0 } else entry.maxNumTokens,
        speculative = legacy.speculative ?: entry.speculative,
        visionBackend = legacy.vision ?: entry.visionBackend,
        audioBackend = legacy.audio ?: entry.audioBackend,
    )
}
