package com.aanand.edgeaicore

/** Where a row of the Models list stands, before it is put into words ([ModelsPolicy.state]). */
sealed interface RowState {
    data class ReadyOn(val backend: String) : RowState
    data class LoadingOn(val backend: String) : RowState
    data object NotLoaded : RowState
    data object NotEnoughMemory : RowState

    /** A load failed; [reason] is the registry's plain-words reason (empty when it gave none). */
    data class CouldntLoad(val reason: String) : RowState

    /** The file is being copied: [figures] is "210 of 485 MB" and [permille] how far the bar is (0 to 1000), -1 when the size is unknown. */
    data class Copying(val figures: String, val permille: Int) : RowState
}

/** One row of the Models list: the id apps ask for, its kind, its size as a figure and where it stands. */
data class ModelRow(val id: String, val kind: EntryKind, val size: String, val state: RowState)

/** The rows of one kind under its label. */
data class ModelSection(val kind: EntryKind, val rows: List<ModelRow>)

/** A file being copied in: its id, its kind (read from the file before copying), its size and how much is copied. */
data class AddingModel(val id: String, val kind: EntryKind, val copiedBytes: Long, val totalBytes: Long)

/** Why a picked file was refused before anything was copied. */
sealed interface AddRefusal {
    /** Another model already has this id. */
    data class AlreadyAdded(val id: String) : AddRefusal

    /** LiteRT-LM cannot read the file, or it is not a model this app can serve. */
    data object CannotRun : AddRefusal
}

/** The phone's memory as the facts box shows it: what is available now (`MemAvailable`) and the total. */
data class PhoneMemory(val freeBytes: Long, val totalBytes: Long)

/**
 * What the Models tab shows, decided in plain Kotlin: the sections (Chat, then Embedding, a kind with no model left out), each
 * row's state, the figures, the name a picked file becomes, and whether the list is ruled. `ModelsTab` puts these into words and views.
 */
object ModelsPolicy {
    /** With more rows than this the list is long enough to scroll on a phone, so it is ruled, not boxed (rule book 7.8). */
    const val RULED_AFTER_ROWS = 6

    /**
     * The model the Run server switch starts (the Server tab's one-model list until AEAC-64): the first chat model, one kept
     * loaded before the others; null with no chat model; the switch then starts the kept-loaded set, see [embeddingToKeep].
     */
    fun startEntry(entries: List<ModelEntry>): ModelEntry? =
        entries.filter { it.kind == EntryKind.CHAT }.sortedByDescending { it.keepLoaded }.firstOrNull()

    /** Whether the Run server switch has a model to start: any added model, of either kind (the server is Ready while one of them is). */
    fun canRunServer(entries: List<ModelEntry>): Boolean = entries.isNotEmpty()

    /**
     * The model the switch must keep loaded so that a start of the kept-loaded set has something to run when no chat model starts
     * it ([startEntry] is null): the first embedding model, or null when one is kept loaded already or there is none.
     */
    fun embeddingToKeep(entries: List<ModelEntry>): ModelEntry? =
        if (startEntry(entries) != null || entries.any { it.keepLoaded }) null else entries.firstOrNull { it.kind == EntryKind.EMBEDDING }

    /** The extensions a model file's name may end in ([LoadedModel.idFromPath] drops them to make the id). */
    private val EXTENSIONS = listOf(".litertlm", ".bin", ".tflite")

    /** The extension added to a name that has none of them. */
    const val DEFAULT_EXTENSION = ".litertlm"

    /** Two dots or more in a row: never kept (a `..` is a way up a path), a single dot stands in. */
    private val DOT_RUNS = Regex("\\.{2,}")

    /** The first bytes of every LiteRT-LM model file. */
    private val MAGIC = "LITERTLM".toByteArray(Charsets.US_ASCII)

    /** How many bytes of a file [isModelHeader] needs. */
    val HEADER_BYTES = MAGIC.size

    /** Whether [header] (the first bytes of a file) starts like a LiteRT-LM file; anything else cannot be read, so it is refused before it is copied. */
    fun isModelHeader(header: ByteArray): Boolean = header.size >= MAGIC.size && header.copyOf(MAGIC.size).contentEquals(MAGIC)

    /** The name used when the picker gives none (or only separators and dots). */
    const val FALLBACK_NAME = "model$DEFAULT_EXTENSION"

    /**
     * Chat first, then Embedding; a kind with no row is left out. [adding] is shown as a row of its kind, at the end of it, until
     * the registry has an entry of that id (the moment the copy is done, so the model is never listed twice).
     */
    fun sections(entries: List<ModelEntry>, adding: AddingModel?): List<ModelSection> {
        val copying = adding?.takeIf { a -> entries.none { it.id == a.id } }
        return EntryKind.entries.mapNotNull { kind ->
            val rows = entries.filter { it.kind == kind }.map(::row) + listOfNotNull(copying?.takeIf { it.kind == kind }?.let(::copyingRow))
            if (rows.isEmpty()) null else ModelSection(kind, rows)
        }
    }

    fun row(entry: ModelEntry) = ModelRow(entry.id, entry.kind, ModelCopyFigures.size(entry.sizeBytes), state(entry))

    private fun copyingRow(adding: AddingModel) = ModelRow(
        adding.id, adding.kind, ModelCopyFigures.size(adding.totalBytes),
        RowState.Copying(
            if (adding.totalBytes > 0) ModelCopyFigures.progress(adding.copiedBytes, adding.totalBytes) else ModelCopyFigures.size(adding.copiedBytes),
            permille(adding.copiedBytes, adding.totalBytes),
        ),
    )

    /** How far a copy is on a 0 to 1000 bar; -1 when the total is not known. */
    fun permille(copied: Long, total: Long): Int = if (total <= 0) -1 else (minOf(copied, total) * 1000 / total).toInt()

    /** A refused memory load (the registry holds both figures) is its own state; any other failure says its reason. */
    fun state(entry: ModelEntry): RowState = when (entry.state) {
        EntryState.READY -> RowState.ReadyOn(entry.activeBackend ?: entry.backend)
        EntryState.LOADING -> RowState.LoadingOn(entry.backend)
        EntryState.UNLOADED -> RowState.NotLoaded
        EntryState.FAILED ->
            if (entry.refusedFreeBytes != null && entry.refusedNeededBytes != null) RowState.NotEnoughMemory
            else RowState.CouldntLoad(entry.failureReason.orEmpty())
    }

    /** Whether the whole list is ruled: more rows than [RULED_AFTER_ROWS]. */
    fun ruled(sections: List<ModelSection>): Boolean = sections.sumOf { it.rows.size } > RULED_AFTER_ROWS

    /** The second line: its parts joined by the middle dot, as drawn ("Chat · 3.6 GB · Ready on GPU"). */
    fun secondLine(kindWord: String, size: String, stateWord: String) = listOf(kindWord, size, stateWord).joinToString(SEPARATOR)

    const val SEPARATOR = " · "

    /** The file name a picker's name becomes: no path (either separator), no `..`, no control characters, a known extension. Never empty. */
    fun cleanFileName(raw: String?): String {
        val base = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() }
            .replace(DOT_RUNS, ".")
            .trim().trim('.').trim()
        if (base.isEmpty()) return FALLBACK_NAME
        return if (EXTENSIONS.any { base.endsWith(it) }) base else base + DEFAULT_EXTENSION
    }

    /** The id a picked file would have once copied. */
    fun idOf(rawName: String?): String = LoadedModel.idFromPath(cleanFileName(rawName))

    /** The refusal for a file named [rawName] when [takenIds] are the ids in the registry, or null when its id is free. */
    fun refusalFor(rawName: String?, takenIds: Collection<String>): AddRefusal? =
        idOf(rawName).takeIf { it in takenIds }?.let { AddRefusal.AlreadyAdded(it) }

    /** The facts line's two figures: "4.2 GB" available now, of "7.6 GB" (null when the phone gave no total). */
    fun memoryFigures(memory: PhoneMemory): Pair<String, String>? =
        if (memory.totalBytes <= 0) null else ModelCopyFigures.size(memory.freeBytes.coerceIn(0, memory.totalBytes)) to ModelCopyFigures.size(memory.totalBytes)
}
