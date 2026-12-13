package com.aanand.edgeaicore

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import dev.architanand.console.views.R as ConsoleR

/**
 * One model's page, under the Models tab (edge.mjs `MP`): its facts, Keep loaded, the Engine and Encoders settings and Remove model.
 * [show] binds the page to a model; every setting is written to that model's entry in [ModelRegistry] (never to shared
 * preferences), saved as it is made with "Saving" then "Saved" (or "Not saved" while the context size box holds a bad number), and
 * applies the next time that model loads. What each part shows is decided in [ModelPagePolicy]; this class puts it into views and
 * words. [MainActivity.render] hands [render] the server status, for the loaded model's facts and the note about its limit.
 * Logs no model path, token or prompt.
 */
class ModelPage(private val host: TabHost) {
    private val activity = host.activity
    private val registry = ModelRegistry.getInstance(activity)
    private val memory = MemoryReader.of(activity)
    private val inflater = android.view.LayoutInflater.from(activity)
    private val page: View = activity.findViewById(R.id.page_model)
    private val factsBox: LinearLayout = activity.findViewById(R.id.model_facts)
    private val switchKeep: MaterialSwitch = activity.findViewById(R.id.switch_keep_loaded)
    private val tvKeepLine: TextView = activity.findViewById(R.id.tv_keep_loaded_line)
    private val rgBackend: RadioGroup = activity.findViewById(R.id.rg_backend)
    private val rgSpeculative: RadioGroup = activity.findViewById(R.id.rg_speculative)
    private val rgVisionBackend: RadioGroup = activity.findViewById(R.id.rg_vision_backend)
    private val rgAudioBackend: RadioGroup = activity.findViewById(R.id.rg_audio_backend)
    private val rowContextSize: View = activity.findViewById(R.id.row_context_size)
    private val rowSpeculative: View = activity.findViewById(R.id.row_speculative)
    private val etContextSize: EditText = activity.findViewById(R.id.et_context_size)
    private val tvContextSizeReason: TextView = activity.findViewById(R.id.tv_context_size_reason)
    private val tvContextSizeNote: TextView = activity.findViewById(R.id.tv_context_size_note)
    private val ivSettingsLight: ImageView = activity.findViewById(R.id.iv_settings_light)
    private val tvSettingsState: TextView = activity.findViewById(R.id.tv_settings_state)
    private val boxRemove: View = activity.findViewById(R.id.box_remove)
    private val rowRemove: View = activity.findViewById(R.id.row_remove)
    private val confirmRemove: ConfirmRowView = activity.findViewById(R.id.confirm_remove)
    private val confirmRemoveHost: View = activity.findViewById(R.id.confirm_remove_host)

    /** The model this page shows; null until one is opened. */
    var modelId: String? = null
        private set
    private var populating = false
    private var saving = false
    private var shownFacts: List<ShownFact> = emptyList()

    /** The models whose context size box holds a bad number (not saved, so the saved size is still the last good one). */
    private val invalidContext = mutableSetOf<String>()

    init {
        listOf(rgBackend, rgSpeculative, rgVisionBackend, rgAudioBackend).forEach(host.ui::fitSegments)
        setUpListeners()
    }

    /** Whether the context size box of [id]'s page holds a bad number: a start of that model is refused until it is fixed. */
    fun contextSizeInvalid(id: String): Boolean = id in invalidContext

    /**
     * Binds the page to the model [id] and shows its saved settings, without saving anything. When the activity is made again (a night
     * switch, a turn), Android puts back what was typed in the box after this runs; one posted check then treats a changed box the
     * person is no longer in as left, so a bad number is shown as bad again (and a good one saved).
     */
    fun show(id: String) {
        if (etContextSize.hasFocus()) etContextSize.clearFocus() // commits for the page it was typed on
        if (modelId != id) {
            confirmRemove.keep()
            // A model's page starts at its top, not where the last one was left.
            page.scrollTo(0, 0)
        }
        modelId = id
        val entry = registry.get(id) ?: return
        populating = true
        rgBackend.check(
            when (entry.backend) {
                BACKEND_CPU -> R.id.rb_cpu
                BACKEND_NPU -> R.id.rb_npu
                else -> R.id.rb_gpu
            },
        )
        rgSpeculative.check(
            when (SpeculativeDecodingOption.fromStored(entry.speculative)) {
                SpeculativeDecodingOption.OFF -> R.id.rb_spec_off
                SpeculativeDecodingOption.ON -> R.id.rb_spec_on
                SpeculativeDecodingOption.ADAPTIVE -> R.id.rb_spec_adaptive
            },
        )
        rgVisionBackend.check(encoderRadioId(EncoderBackendOption.fromStored(entry.visionBackend), R.id.rb_vision_auto, R.id.rb_vision_cpu, R.id.rb_vision_gpu))
        rgAudioBackend.check(encoderRadioId(EncoderBackendOption.fromStored(entry.audioBackend), R.id.rb_audio_auto, R.id.rb_audio_cpu, R.id.rb_audio_gpu))
        val size = entry.maxNumTokens
        // lint SetTextI18n: no bare number text
        etContextSize.setText(if (size != null && size > 0) String.format(Locale.ROOT, "%d", size) else "")
        populating = false
        invalidContext.remove(id)
        val restoredText = etContextSize.text.toString()
        etContextSize.post {
            if (modelId == id && !etContextSize.hasFocus() && etContextSize.text.toString() != restoredText) commitContextSize()
        }
        renderSaveState()
    }

    /** The person leaves the page: a box still being typed in is checked now, for this model. */
    fun leave() {
        if (etContextSize.hasFocus()) etContextSize.clearFocus()
        // The next model page opened, this one included, starts at its top.
        modelId = null
        confirmRemove.keep()
    }

    /** The page from the registry and the server status: facts, Keep loaded, the settings that apply to this kind, the box's error and note. */
    fun render(status: ServerStatusSnapshot) {
        val id = modelId ?: return
        // The model is gone (removed while this page was being remade): back to the list.
        val entry = registry.get(id) ?: return host.openModels()
        renderFacts(entry, status)
        renderKeepLoaded(entry)
        renderRemove(id)
        val settings = ModelPagePolicy.settings(entry.kind)
        rowContextSize.visibility = if (ModelSetting.CONTEXT_SIZE in settings) View.VISIBLE else View.GONE
        rowSpeculative.visibility = if (ModelSetting.SPECULATIVE in settings) View.VISIBLE else View.GONE
        val bad = id in invalidContext
        etContextSize.isActivated = bad
        tvContextSizeReason.text = activity.getString(R.string.context_size_invalid)
        tvContextSizeReason.visibility = if (bad) View.VISIBLE else View.GONE
        renderSaveState()
        renderContextNote(entry, status)
    }

    /** While a model is being removed its question shows on its own page only; another model's page keeps its Remove row, and Keep loaded is not changed under the removal. */
    private fun renderRemove(id: String) {
        val own = removingId == null || removingId == id
        confirmRemoveHost.visibility = if (own) View.VISIBLE else View.GONE
        boxRemove.visibility = if (own && confirmRemove.state != ConfirmRowState.REST) View.GONE else View.VISIBLE
        switchKeep.isEnabled = switchKeep.isEnabled && removingId != id
    }

    private data class ShownFact(val label: String, val value: String, val mono: Boolean)

    private fun renderFacts(entry: ModelEntry, status: ServerStatusSnapshot) {
        val facts = ModelPagePolicy.facts(entry, ContextPanel.server(status)).map { fact ->
            ShownFact(activity.getString(labelRes(fact.label)), factWords(fact), fact.label == FactLabel.APPS_ASK_FOR)
        }
        if (facts == shownFacts) return
        shownFacts = facts
        factsBox.removeAllViews()
        for (fact in facts) {
            val row = inflater.inflate(R.layout.row_fact, factsBox, false)
            row.findViewById<TextView>(R.id.tv_fact_label).text = fact.label
            val value = row.findViewById<TextView>(R.id.tv_fact_value)
            value.text = fact.value
            if (fact.mono) value.setTextAppearance(R.style.TextAppearance_Console_Address)
            factsBox.addView(row)
            if (factsBox.childCount > 1) {
                (row.layoutParams as ViewGroup.MarginLayoutParams).topMargin = activity.resources.getDimensionPixelSize(ConsoleR.dimen.console_space_4)
            }
        }
    }

    @StringRes
    private fun labelRes(label: FactLabel) = when (label) {
        FactLabel.KIND -> R.string.fact_kind
        FactLabel.APPS_ASK_FOR -> R.string.fact_apps_ask_for
        FactLabel.SIZE -> R.string.fact_size
        FactLabel.TAKES -> R.string.fact_takes
        FactLabel.CONTEXT_SIZE -> R.string.fact_context_size
        FactLabel.MODEL_ALLOWS -> R.string.fact_model_allows
        FactLabel.ALSO_RUNNING -> R.string.fact_also_running
        FactLabel.VECTOR_LENGTH -> R.string.fact_vector_length
    }

    private fun factWords(fact: Fact): String = when (val v = fact.value) {
        is FactValue.Kind -> activity.getString(if (v.kind == EntryKind.CHAT) R.string.model_kind_chat else R.string.model_kind_embedding)
        is FactValue.Id -> v.id
        is FactValue.Size -> ModelCopyFigures.size(v.bytes)
        is FactValue.Takes -> activity.getString(takesRes(v.words))
        is FactValue.VectorLength -> vectorWords(v.sizes)
        is FactValue.Context -> contextWords(fact.label, v.server)
    }

    private fun takesRes(words: TakesWords) = when (words) {
        TakesWords.TEXT -> R.string.takes_text
        TakesWords.TEXT_PICTURES -> R.string.takes_text_pictures
        TakesWords.TEXT_SOUND -> R.string.takes_text_sound
        TakesWords.TEXT_PICTURES_SOUND -> R.string.takes_text_pictures_sound
    }

    /** "768, or 512, 256 or 128 when asked": the model's own length, then the shorter ones it gives when asked. */
    private fun vectorWords(sizes: List<Int>): String {
        val own = ContextSizeInput.grouped(sizes.first())
        val more = sizes.drop(1).map(ContextSizeInput::grouped)
        if (more.isEmpty()) return activity.getString(R.string.vector_length_only, own)
        val list = if (more.size == 1) more.first() else activity.getString(R.string.list_or, more.dropLast(1).joinToString(", "), more.last())
        return activity.getString(R.string.vector_length_asked, own, list)
    }

    /** The loaded model's facts, in the words the Server tab used. */
    private fun contextWords(label: FactLabel, server: ServerContext): String = when (label) {
        FactLabel.CONTEXT_SIZE ->
            server.tokens?.let { activity.getString(R.string.fact_context_tokens, it) } ?: activity.getString(R.string.fact_context_model_own)
        FactLabel.MODEL_ALLOWS -> when (server.allows) {
            Allows.NONE -> activity.getString(R.string.fact_allows_none)
            Allows.DYNAMIC -> activity.getString(R.string.fact_allows_dynamic, server.declared)
            Allows.FIXED -> activity.getString(R.string.fact_allows_fixed, server.declared)
        }
        else -> {
            val runs = server.runs
            listOfNotNull(
                runs?.speculative?.let { activity.getString(R.string.fact_running_speculative, it) },
                when (server.encoders) {
                    Encoders.BOTH -> activity.getString(R.string.fact_running_encoders, runs?.vision, runs?.audio)
                    Encoders.VISION -> activity.getString(R.string.fact_running_vision, runs?.vision)
                    Encoders.AUDIO -> activity.getString(R.string.fact_running_audio, runs?.audio)
                    Encoders.NONE -> null
                },
            ).joinToString(". ")
        }
    }

    private fun renderKeepLoaded(entry: ModelEntry) {
        val total = memory.totalBytes()
        val loaded = registry.snapshot().filter { it.state == EntryState.READY && it.id != entry.id }
        val look = ModelPagePolicy.keepLoaded(
            entry, MemoryPolicy.roomBytes(total, loaded), warn = MemoryPolicy.warns(memory.availableBytes(), total, listOf(entry)),
        )
        switchKeep.isChecked = look.checked
        switchKeep.isEnabled = !look.offLook
        tvKeepLine.text = when (val line = look.line) {
            is KeepLine.Ready ->
                activity.getString(if (line.keep) R.string.keep_line_ready_keep else R.string.keep_line_ready_unloading, line.backend)
            is KeepLine.Loading -> activity.getString(R.string.keep_line_loading, line.backend)
            is KeepLine.NotLoaded -> activity.getString(if (line.keep) R.string.keep_line_not_loaded_keep else R.string.keep_line_not_loaded)
            is KeepLine.NotEnoughMemory ->
                activity.getString(R.string.keep_line_no_memory, ModelCopyFigures.size(line.freeBytes), ModelCopyFigures.size(line.neededBytes))
            is KeepLine.Failed ->
                if (line.reason.isEmpty()) activity.getString(R.string.model_state_failed_bare) else activity.getString(R.string.model_state_failed, line.reason)
        }.let { if (look.warning) it + " " + activity.getString(R.string.keep_line_tight_memory) else it }
    }

    /** The note about the running model's maximum for the size in the box (decided in [ContextSizeInput.noteFor]), named by this model. */
    private fun renderContextNote(entry: ModelEntry, status: ServerStatusSnapshot) {
        val reading = ContextPanel.noteReading(status)?.takeIf { it.modelId == entry.id }
        val note = ContextSizeInput.noteFor(etContextSize.text.toString(), reading)
        tvContextSizeNote.visibility = if (note == null) View.GONE else View.VISIBLE
        if (note != null) {
            val declared = ContextSizeInput.grouped(note.declared)
            tvContextSizeNote.text = if (note.fit == ContextFit.ABOVE_DYNAMIC) {
                activity.getString(R.string.context_note_dynamic, note.modelId, declared, ContextSizeInput.grouped(note.typed))
            } else {
                activity.getString(R.string.context_note_clamped, note.modelId, declared)
            }
        }
    }

    /** Settings apply at once (rule book 7.7): each change is saved to this model's entry as it is made. */
    private fun setUpListeners() {
        switchKeep.setOnClickListener { modelId?.let { setKeepLoaded(it, switchKeep.isChecked) } }
        rgBackend.setOnCheckedChangeListener { _, checked -> save { copy(backend = backendName(checked)) } }
        rgSpeculative.setOnCheckedChangeListener { _, checked -> save { copy(speculative = speculativeOption(checked).name) } }
        rgVisionBackend.setOnCheckedChangeListener { _, checked ->
            save { copy(visionBackend = encoderOption(checked, R.id.rb_vision_cpu, R.id.rb_vision_gpu).name) }
        }
        rgAudioBackend.setOnCheckedChangeListener { _, checked ->
            save { copy(audioBackend = encoderOption(checked, R.id.rb_audio_cpu, R.id.rb_audio_gpu).name) }
        }
        // The note about the running model's maximum follows the text as it is typed; the box itself is checked below.
        etContextSize.doAfterTextChanged { host.render() }
        // Checked when the person leaves the box or presses Done, never while they type.
        etContextSize.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commitContextSize() }
        etContextSize.setOnEditorActionListener { view, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            view.clearFocus()
            WindowCompat.getInsetsController(activity.window, view).hide(WindowInsetsCompat.Type.ime())
            true
        }
        rowRemove.setOnClickListener { askToRemove() }
    }

    private fun commitContextSize() {
        val id = modelId ?: return
        if (populating) return
        val stored = ContextSizeInput.toStored(ContextSizeInput.parse(etContextSize.text.toString()))
        if (stored == null) invalidContext.add(id) else invalidContext.remove(id)
        host.render()
        if (stored != null) saveFor(id) { copy(maxNumTokens = stored.takeIf { it > 0 }) }
    }

    private fun save(change: ModelEntry.() -> ModelEntry) {
        if (populating) return
        modelId?.let { saveFor(it, change) }
    }

    /** Writes one setting to the entry [id]: "Saving" shows while it is written, "Saved" once the registry holds it. */
    private fun saveFor(id: String, change: ModelEntry.() -> ModelEntry) {
        saving = true
        renderSaveState()
        try {
            registry.update(id) { it.change() }
        } catch (e: UnknownModelException) {
            Log.w(TAG, "A setting was changed on a model that is gone")
        }
        tvSettingsState.post {
            saving = false
            renderSaveState()
        }
    }

    /** The light and word at the Engine heading: Not saved while the box holds a bad number, else Saving during a write, else Saved. */
    private fun renderSaveState() {
        val state = when {
            modelId in invalidContext -> SaveState.NOT_SAVED
            saving -> SaveState.SAVING
            else -> SaveState.SAVED
        }
        ivSettingsLight.setImageLevel(state.lightLevel)
        tvSettingsState.text = activity.getString(state.word)
    }

    /**
     * Keep loaded: on loads the model now when the server runs (and whenever it starts); off unloads it once its requests finish.
     * Nothing else is unloaded.
     */
    private fun setKeepLoaded(id: String, on: Boolean) {
        val entry = registry.get(id) ?: return
        if (removingId == id) return
        try {
            registry.setKeepLoaded(id, on)
        } catch (e: UnknownModelException) {
            return host.openModels()
        }
        if (on && ModelPagePolicy.serverRuns(ServerStatusStore.current.kind)) {
            sendToService(Intent(activity, InferenceService::class.java).apply { action = InferenceService.ACTION_START_SERVER }, foreground = true)
        } else if (!on && ModelPagePolicy.needsUnloadBeforeRemoval(entry)) {
            sendUnload(id)
        }
        host.render()
    }

    private fun sendUnload(id: String) {
        sendToService(
            Intent(activity, InferenceService::class.java).apply {
                action = InferenceService.ACTION_UNLOAD_MODEL
                putExtra(InferenceService.EXTRA_MODEL_ID, id)
            },
            foreground = false,
        )
    }

    private fun sendToService(intent: Intent, foreground: Boolean) {
        try {
            if (foreground) activity.startForegroundService(intent) else activity.startService(intent)
        } catch (e: IllegalStateException) {
            couldNotReachService(e)
        } catch (e: SecurityException) {
            couldNotReachService(e)
        }
    }

    private fun couldNotReachService(e: Exception) {
        Log.e(TAG, "Could not reach the inference service", e)
        host.ui.brief(activity.getString(R.string.service_unreachable))
    }

    /** Remove model: the row becomes the question in place (7.8); Keep puts the row back. */
    private fun askToRemove() {
        val id = modelId ?: return
        if (removingId != null) return
        boxRemove.visibility = View.GONE
        confirmRemove.ask(
            host.ui, activity.getString(R.string.remove_question, id), activity.getString(R.string.remove_verb), activity.getString(R.string.remove_busy),
            onVerb = { remove(id) },
            onKeep = { boxRemove.visibility = View.VISIBLE },
        )
    }

    /** Unloads [id] when its last request ends, removes its entry and deletes the app's copy, then returns to the Models tab. */
    private fun remove(id: String) {
        removingId = id
        val wasKept = registry.get(id)?.keepLoaded == true
        val ui = host
        val context = activity
        scope.launch {
            val removed = removeModel(id)
            withContext(Dispatchers.Main) {
                removingId = null
                // A recreated activity has its own page; this one may be gone.
                if (context.isDestroyed) return@withContext
                confirmRemove.finish()
                boxRemove.visibility = View.VISIBLE
                if (removed) {
                    invalidContext.remove(id)
                    ui.appendLog(context.getString(R.string.log_model_removed, id))
                    if (modelId == null || modelId == id) ui.openModels()
                } else {
                    // Still there: Keep loaded is as the person had it.
                    if (wasKept && registry.get(id) != null) registry.setKeepLoaded(id, true)
                    ui.ui.brief(context.getString(R.string.remove_failed, id))
                }
                ui.render()
            }
        }
    }

    /** True when the entry is gone (also when it was already). The person's original file is never touched: only the app's own copy is deleted. */
    private suspend fun removeModel(id: String): Boolean {
        repeat(REMOVE_ATTEMPTS) {
            val entry = registry.get(id) ?: return true
            if (ModelPagePolicy.needsUnloadBeforeRemoval(entry)) {
                // Off first, so nothing loads it again; the service closes the engine once its requests finish.
                registry.setKeepLoaded(id, false)
                withContext(Dispatchers.Main) { sendUnload(id) }
                val deadline = System.currentTimeMillis() + ModelHost.UNLOAD_WAIT_MS + UNLOAD_MARGIN_MS
                while (registry.get(id)?.let(ModelPagePolicy::needsUnloadBeforeRemoval) == true && System.currentTimeMillis() < deadline) delay(POLL_MS)
            }
            try {
                val removed = registry.remove(id)
                if (!removed.deleteOwnCopy(activity.filesDir)) Log.w(TAG, "The copy of a removed model was not deleted")
                return true
            } catch (e: UnknownModelException) {
                return true
            } catch (e: ModelInUseException) {
                Log.w(TAG, "The model was loaded again before it could be removed")
            }
        }
        return false
    }

    private fun backendName(checkedId: Int) = when (checkedId) {
        R.id.rb_cpu -> BACKEND_CPU
        R.id.rb_npu -> BACKEND_NPU
        else -> BACKEND_GPU
    }

    private fun speculativeOption(checkedId: Int) = when (checkedId) {
        R.id.rb_spec_off -> SpeculativeDecodingOption.OFF
        R.id.rb_spec_on -> SpeculativeDecodingOption.ON
        else -> SpeculativeDecodingOption.ADAPTIVE
    }

    private fun encoderRadioId(option: EncoderBackendOption, autoId: Int, cpuId: Int, gpuId: Int) = when (option) {
        EncoderBackendOption.AUTO -> autoId
        EncoderBackendOption.CPU -> cpuId
        EncoderBackendOption.GPU -> gpuId
    }

    private fun encoderOption(checkedId: Int, cpuId: Int, gpuId: Int) = when (checkedId) {
        cpuId -> EncoderBackendOption.CPU
        gpuId -> EncoderBackendOption.GPU
        else -> EncoderBackendOption.AUTO
    }

    companion object {
        private const val TAG = "ModelPage"
        private const val BACKEND_CPU = "CPU"
        private const val BACKEND_GPU = "GPU"
        private const val BACKEND_NPU = "NPU"
        private const val REMOVE_ATTEMPTS = 2
        private const val UNLOAD_MARGIN_MS = 15_000L
        private const val POLL_MS = 200L

        /**
         * Removals run on the process's own scope: one that has begun finishes (unload, entry, copy) even if the activity is made again
         * meanwhile. The model being removed, so the page of another model is left alone while it runs.
         */
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var removingId: String? = null

        /** The keys the 3.0.0 Backend page saved its one set of settings under, in the UI's prefs (read once, to migrate them). */
        private const val LEGACY_KEY_CONTEXT_SIZE = "context_size"
        private const val LEGACY_KEY_SPECULATIVE = "speculative_decoding"
        private const val LEGACY_KEY_VISION_BACKEND = "vision_backend"
        private const val LEGACY_KEY_AUDIO_BACKEND = "audio_backend"
        private const val LEGACY_KEY_BACKEND = "backend"
        private const val KEY_SETTINGS_MIGRATED = "model_settings_migrated"

        /**
         * The old single set of settings (what the 3.0.0 Backend page kept in the UI's preferences) becomes the settings of the
         * 3.0.0 model, once; the old keys are removed. [uiPath] is the model path the 3.0.0 UI kept. With no model to hold them
         * yet the settings wait, so a model migrated later still gets them.
         */
        fun migrateLegacySettings(context: Context, registry: ModelRegistry, uiPath: String?) {
            val prefs = context.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
            if (prefs.getBoolean(KEY_SETTINGS_MIGRATED, false)) return
            val legacy = LegacyUiSettings(
                backend = prefs.getString(LEGACY_KEY_BACKEND, null),
                contextSize = if (prefs.contains(LEGACY_KEY_CONTEXT_SIZE)) prefs.getInt(LEGACY_KEY_CONTEXT_SIZE, 0) else null,
                speculative = prefs.getString(LEGACY_KEY_SPECULATIVE, null),
                vision = prefs.getString(LEGACY_KEY_VISION_BACKEND, null),
                audio = prefs.getString(LEGACY_KEY_AUDIO_BACKEND, null),
            )
            if (!legacy.isEmpty) {
                val target = ModelSettingsMigration.target(registry.snapshot(), uiPath) ?: return
                registry.update(target.id) { ModelSettingsMigration.apply(it, legacy) }
            }
            prefs.edit {
                remove(LEGACY_KEY_BACKEND); remove(LEGACY_KEY_CONTEXT_SIZE); remove(LEGACY_KEY_SPECULATIVE)
                remove(LEGACY_KEY_VISION_BACKEND); remove(LEGACY_KEY_AUDIO_BACKEND)
                putBoolean(KEY_SETTINGS_MIGRATED, true)
            }
        }

        /** The word at the Engine heading and its light: a level of `drawable/status_light.xml`, which follows [ServerStatus] order. */
        private enum class SaveState(@StringRes val word: Int, val lightLevel: Int) {
            SAVING(R.string.settings_saving, ServerStatus.STARTING.ordinal),
            SAVED(R.string.settings_saved, ServerStatus.READY.ordinal),
            NOT_SAVED(R.string.settings_not_saved, ServerStatus.ERROR.ordinal),
        }
    }
}
