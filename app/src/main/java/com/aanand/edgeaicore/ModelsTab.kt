package com.aanand.edgeaicore

import android.app.ActivityManager
import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The Models tab: Add model, the phone's memory, and the models of [ModelRegistry] by kind, each a row that opens the model
 * (its own page). With none, the dead end of rule book 7.13.
 *
 * Adding a model picks a file, refuses it before anything is copied when its id is taken or LiteRT-LM cannot read it, reads its kind,
 * copies it into the app's files while its row shows how far it is, and then adds an entry to the registry with Keep loaded off.
 * Nothing here loads, unloads or replaces a model, so the others keep serving while a file copies. What each part shows is
 * decided in [ModelsPolicy]; this class only puts it into views and words.
 */
class ModelsTab(
    private val host: TabHost,
    private val addModelLauncher: ActivityResultLauncher<Intent>,
) {
    private val activity = host.activity
    private val registry = ModelRegistry.getInstance(activity)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val page: View = activity.findViewById(R.id.page_models)
    private val list: View = activity.findViewById(R.id.models_list)
    private val empty: View = activity.findViewById(R.id.models_empty)
    private val sectionsHost: ViewGroup = activity.findViewById(R.id.models_sections)
    private val notice: View = activity.findViewById(R.id.notice_models)
    private val btnAdd: MaterialButton = activity.findViewById(R.id.btn_add_model)
    private val btnAddEmpty: MaterialButton = activity.findViewById(R.id.btn_add_model_empty)
    private val tvMemory: TextView = activity.findViewById(R.id.tv_models_memory)
    private val labels = mapOf(btnAdd to btnAdd.text, btnAddEmpty to btnAddEmpty.text)
    private val inflater = LayoutInflater.from(activity)

    // A copy outlives the activity (a rotation makes a new tab object), so its state is the process's, not this object's.
    private var adding: AddingModel?
        get() = addingNow
        set(value) { addingNow = value }
    private var checking: Boolean
        get() = checkingNow
        set(value) { checkingNow = value }

    /** Why the last picked file was refused; shown as the red notice until another file is picked. */
    private var refusal: AddRefusal? = null
    private var memory: PhoneMemory? = null
    private var lastProgressPost = 0L

    /** Migrates 3.0.0's saved model into the list, so an upgrade shows it before the server has run, and listens for the buttons. */
    fun restore() {
        val uiPath = activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).getString(LEGACY_KEY_MODEL_PATH, null)
        InferenceService.migrateLegacyModel(activity, registry, uiPath)
        // The single set of settings 3.0.0 kept becomes the settings of that model (every model has its own now).
        ModelPage.migrateLegacySettings(activity, registry, uiPath)
        // A copy cut short by the process ending leaves its .part file; none is being written when nothing is checking.
        if (!checking) activity.filesDir.listFiles { f -> f.name.endsWith(PART_SUFFIX) }?.forEach { it.delete() }
        btnAdd.setOnClickListener { openPicker() }
        btnAddEmpty.setOnClickListener { openPicker() }
        refreshMemory()
    }

    /** Reads the phone's free and total memory (when the tab shows). */
    fun refreshMemory() {
        val info = ActivityManager.MemoryInfo()
        activity.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        memory = PhoneMemory(info.availMem, info.totalMem)
        render()
    }

    /** Shows the list (or the dead end), the notice and the buttons from the registry and what is being added. Main thread. */
    fun render() {
        val current = adding
        val sections = ModelsPolicy.sections(registry.snapshot(), current)
        list.visibility = if (sections.isEmpty()) View.GONE else View.VISIBLE
        empty.visibility = if (sections.isEmpty()) View.VISIBLE else View.GONE
        val busy = current != null || checking
        for ((button, label) in labels) {
            host.ui.setBusy(button, busy, label, activity.getString(R.string.models_adding))
            // setBusy hands back no icon when not busy; Add model rests with its plus.
            if (!busy) button.setIconResource(R.drawable.ic_plus)
        }
        renderNotice()
        renderMemory()
        renderSections(sections)
    }

    private fun renderNotice() {
        val words = when (val r = refusal) {
            null -> return host.ui.hideNotice(notice)
            is AddRefusal.AlreadyAdded -> activity.getString(R.string.models_already_added, r.id)
            AddRefusal.CannotRun -> activity.getString(R.string.models_cannot_run)
        }
        host.ui.showNotice(notice, words, NoticeKind.BAD, activity.getString(R.string.models_choose_another)) { openPicker() }
    }

    private fun renderMemory() {
        val figures = memory?.let(ModelsPolicy::memoryFigures)
        tvMemory.text = figures?.let { activity.getString(R.string.models_memory_value, it.first, it.second) }.orEmpty()
    }

    private fun renderSections(sections: List<ModelSection>) {
        sectionsHost.removeAllViews()
        val ruled = ModelsPolicy.ruled(sections)
        for (section in sections) {
            val label = inflater.inflate(R.layout.models_section_label, sectionsHost, false) as TextView
            label.setText(if (section.kind == EntryKind.CHAT) R.string.section_chat else R.string.section_embedding)
            sectionsHost.addView(label)
            val rows = inflater.inflate(if (ruled) R.layout.models_list_ruled else R.layout.models_list_boxed, sectionsHost, false) as LinearLayout
            for (row in section.rows) rows.addView(bindRow(rows, row))
            sectionsHost.addView(rows)
        }
    }

    private fun bindRow(parent: ViewGroup, row: ModelRow): View {
        val view = inflater.inflate(R.layout.row_model, parent, false)
        view.findViewById<ImageView>(R.id.iv_model_kind).setImageResource(
            if (row.kind == EntryKind.CHAT) R.drawable.ic_kind_chat else R.drawable.ic_kind_embedding,
        )
        view.findViewById<TextView>(R.id.tv_model_id).text = row.id
        val line = secondLine(row)
        view.findViewById<TextView>(R.id.tv_model_line).text = line
        val main = view.findViewById<View>(R.id.row_main)
        val bar = view.findViewById<LinearProgressIndicator>(R.id.progress_model)
        val copying = row.state as? RowState.Copying
        if (copying == null) {
            main.contentDescription = activity.getString(R.string.model_row_description, row.id, line)
            main.setOnClickListener { host.openModel(row.id) }
            return view
        }
        // A copy is not a model yet: no press, no chevron, a bar under the words.
        main.isClickable = false
        main.background = null
        view.findViewById<View>(R.id.iv_model_chevron).visibility = View.GONE
        bar.visibility = View.INVISIBLE
        if (copying.permille < 0) {
            bar.isIndeterminate = true
        } else {
            bar.isIndeterminate = false
            bar.max = PROGRESS_MAX
            bar.setProgressCompat(copying.permille, false)
        }
        bar.visibility = View.VISIBLE
        return view
    }

    private fun secondLine(row: ModelRow): String {
        val state = when (val s = row.state) {
            is RowState.ReadyOn -> activity.getString(R.string.model_state_ready, s.backend)
            is RowState.LoadingOn -> activity.getString(R.string.model_state_loading, s.backend)
            RowState.NotLoaded -> activity.getString(R.string.model_state_not_loaded)
            RowState.NotEnoughMemory -> activity.getString(R.string.model_state_no_memory)
            is RowState.CouldntLoad ->
                if (s.reason.isEmpty()) activity.getString(R.string.model_state_failed_bare) else activity.getString(R.string.model_state_failed, s.reason)
            is RowState.Copying -> return activity.getString(R.string.model_state_copying, s.figures)
        }
        val kind = activity.getString(if (row.kind == EntryKind.CHAT) R.string.model_kind_chat else R.string.model_kind_embedding)
        return ModelsPolicy.secondLine(kind, row.size, state)
    }

    private fun openPicker() {
        if (adding != null || checking) return
        try {
            addModelLauncher.launch(
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                },
            )
        } catch (e: android.content.ActivityNotFoundException) {
            Log.w(TAG, "No file picker on this phone", e)
            host.ui.brief(activity.getString(R.string.models_no_picker))
        }
    }

    /** The file the person picked: refused before anything is copied, or copied into the app's files and added. */
    fun onModelPicked(uri: Uri) {
        if (adding != null || checking) return
        refusal = null
        checking = true
        render()
        scope.launch {
            try {
                add(uri)
            } catch (e: IOException) {
                copyFailed(e)
            } catch (e: SecurityException) {
                copyFailed(e)
            } catch (e: RuntimeException) {
                // A provider or the native reader failing in a way not named above: the file is not added, the app stays up.
                if (e is kotlinx.coroutines.CancellationException) throw e
                copyFailed(e)
            } finally {
                adding = null
                checking = false
                withContext(Dispatchers.Main) { render() }
            }
        }
    }

    /** An I/O failure while reading or copying the file: logged (the exception's class only) and told to the person. */
    private suspend fun copyFailed(e: Exception) {
        Log.e(TAG, "The model file could not be copied", e)
        withContext(Dispatchers.Main) {
            host.appendLog(activity.getString(R.string.log_copy_failed, e.javaClass.simpleName))
            host.ui.brief(activity.getString(R.string.models_copy_failed))
        }
    }

    /**
     * Checks, copies and adds the picked file; a refusal is shown, an I/O failure is thrown. Off the main thread.
     *
     * LiteRT-LM reads a model by path only, and a picked file has none this app may open, so the file cannot be read in place.
     * Before anything is written the id is checked and the file's first bytes must be LiteRT-LM's (`ModelsPolicy.isModelHeader`);
     * the kind is read from the partly copied file as soon as its metadata is in, and the finished copy is read once more (a file
     * that cannot be read then is deleted and refused, and no entry is made).
     */
    private suspend fun add(uri: Uri) {
        val name = ModelsPolicy.cleanFileName(displayName(uri))
        ModelsPolicy.refusalFor(name, registry.snapshot().map { it.id })?.let { return refuse(it) }
        val id = LoadedModel.idFromPath(name)
        val partFile = File(activity.filesDir, "$name$PART_SUFFIX")
        val source = activity.contentResolver.openInputStream(uri) ?: throw IOException("The file could not be opened")
        try {
            source.use { input ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                // A stream may hand over fewer bytes than asked at first: read until the header is in or the file ends.
                var first = 0
                while (first < ModelsPolicy.HEADER_BYTES) {
                    val n = input.read(buffer, first, buffer.size - first)
                    if (n < 0) break
                    first += n
                }
                if (!ModelsPolicy.isModelHeader(buffer.copyOf(minOf(first, ModelsPolicy.HEADER_BYTES)))) return refuse(AddRefusal.CannotRun)
                val total = sizeOf(uri)
                withContext(Dispatchers.Main) { host.appendLog(activity.getString(R.string.log_copying_model, id)) }
                var kind: EntryKind? = null
                FileOutputStream(partFile).use { output ->
                    var copied = 0L
                    var nextProbe = PROBE_FIRST_BYTES
                    var read = first
                    while (read >= 0) {
                        output.write(buffer, 0, read)
                        copied += read
                        if (kind == null && copied >= nextProbe) {
                            nextProbe += PROBE_EVERY_BYTES
                            kind = inspect(partFile.absolutePath)?.let { EntryKind.of(it.kind) }
                        }
                        val now = System.currentTimeMillis()
                        if (kind != null && now - lastProgressPost >= PROGRESS_INTERVAL_MS) {
                            lastProgressPost = now
                            adding = AddingModel(id, kind, copied, total)
                            withContext(Dispatchers.Main) { render() }
                        }
                        read = input.read(buffer)
                    }
                }
            }
            val capabilities = inspect(partFile.absolutePath) ?: return refuse(AddRefusal.CannotRun)
            val destination = File(activity.filesDir, name)
            if (!partFile.renameTo(destination)) throw IOException("The copy could not be put in place")
            val entry = checkNotNull(ModelRegistry.entryFor(destination.absolutePath, destination.length(), capabilities, ModelEntry.DEFAULT_BACKEND))
            try {
                registry.add(entry)
            } catch (e: DuplicateModelException) {
                destination.delete()
                return refuse(AddRefusal.AlreadyAdded(e.id))
            }
            withContext(Dispatchers.Main) {
                host.appendLog(activity.getString(R.string.log_model_added, entry.id))
                host.modelAdded()
                adding = null
                // The person is still on the list: the new model's page opens, with Keep loaded off.
                if (page.visibility == View.VISIBLE) host.openModel(entry.id)
            }
        } finally {
            partFile.delete()
        }
    }

    /** The picked file's kind and facts, or null when LiteRT-LM cannot read it or the app cannot serve it. */
    private fun inspect(path: String): ModelCapabilities? = try {
        ModelInspector().inspect(path).also(ModelInspector::validate)
    } catch (e: UnsupportedModelException) {
        Log.w(TAG, "The picked file is not a model the app can serve")
        null
    }

    private suspend fun refuse(reason: AddRefusal) = withContext(Dispatchers.Main) {
        refusal = reason
    }

    private fun displayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) return it.getString(0)
            }
        }
        return uri.path
    }

    /** The picked file's size in bytes, or -1 when the provider does not say. */
    private fun sizeOf(uri: Uri): Long {
        if (uri.scheme != "content") return -1
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) return it.getLong(0)
        }
        return -1
    }

    companion object {
        private const val TAG = "ModelsTab"

        /** The file being copied (its row shows how far it is); written from the copying thread, read on the main thread. */
        @Volatile private var addingNow: AddingModel? = null

        /** A file is being read or copied (one at a time, whichever activity started it). */
        @Volatile private var checkingNow = false
        private const val COPY_BUFFER_BYTES = 1 shl 16
        private const val PROGRESS_MAX = 1000
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val PART_SUFFIX = ".part"

        /** The kind is looked for in the partly copied file from this many bytes on, and again every [PROBE_EVERY_BYTES] until it is read. */
        private const val PROBE_FIRST_BYTES = 1L shl 20
        private const val PROBE_EVERY_BYTES = 16L shl 20

        /** The key 3.0.0's Server tab saved the model path under, in the UI's prefs (read once, to migrate it). */
        private const val LEGACY_KEY_MODEL_PATH = "model_path"
    }
}
