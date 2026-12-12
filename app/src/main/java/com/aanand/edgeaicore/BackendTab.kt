package com.aanand.edgeaicore

import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.content.SharedPreferences
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.TextView
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import java.util.Locale

/**
 * The Backend page: the backend, context size, speculative decoding and encoder settings, each saved as it is made, and
 * the note about the running model's maximum. No control here takes its state from [Controls]: [MainActivity.render]
 * hands [render] the server status only, for the context size box and the note. Logs nothing, so it has no `TAG`.
 */
class BackendTab(private val host: TabHost) {
    private val activity = host.activity
    private val rgBackend: RadioGroup = activity.findViewById(R.id.rg_backend)
    private val rgSpeculative: RadioGroup = activity.findViewById(R.id.rg_speculative)
    private val rgVisionBackend: RadioGroup = activity.findViewById(R.id.rg_vision_backend)
    private val rgAudioBackend: RadioGroup = activity.findViewById(R.id.rg_audio_backend)
    private val etContextSize: EditText = activity.findViewById(R.id.et_context_size)
    private val tvContextSizeReason: TextView = activity.findViewById(R.id.tv_context_size_reason)
    private val tvContextSizeNote: TextView = activity.findViewById(R.id.tv_context_size_note)
    private val tvSettingsState: TextView = activity.findViewById(R.id.tv_settings_state)
    private val tvSettingsNote: TextView = activity.findViewById(R.id.tv_settings_note)
    private var contextSizeInvalid = false

    init {
        listOf(rgBackend, rgSpeculative, rgVisionBackend, rgAudioBackend).forEach(host.ui::fitSegments)
    }

    /** Shows the saved settings, then listens for changes, so restoring them saves nothing. */
    fun restore() {
        val prefs = activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        rgSpeculative.check(
            when (SpeculativeDecodingOption.fromStored(prefs.getString(KEY_SPECULATIVE, null))) {
                SpeculativeDecodingOption.OFF -> R.id.rb_spec_off
                SpeculativeDecodingOption.ON -> R.id.rb_spec_on
                SpeculativeDecodingOption.ADAPTIVE -> R.id.rb_spec_adaptive
            }
        )
        rgVisionBackend.check(encoderRadioId(EncoderBackendOption.fromStored(prefs.getString(KEY_VISION_BACKEND, null)), R.id.rb_vision_auto, R.id.rb_vision_cpu, R.id.rb_vision_gpu))
        rgAudioBackend.check(encoderRadioId(EncoderBackendOption.fromStored(prefs.getString(KEY_AUDIO_BACKEND, null)), R.id.rb_audio_auto, R.id.rb_audio_cpu, R.id.rb_audio_gpu))
        rgBackend.check(
            when (prefs.getString(KEY_BACKEND, null)) {
                BACKEND_CPU -> R.id.rb_cpu
                BACKEND_NPU -> R.id.rb_npu
                else -> R.id.rb_gpu
            }
        )
        val savedContextSize = prefs.getInt(KEY_CONTEXT_SIZE, 0)
        if (savedContextSize > 0) etContextSize.setText(String.format(Locale.ROOT, "%d", savedContextSize)) // lint SetTextI18n: no bare number text
        setUpSettingsListeners()
    }

    /** The box's error edge and reason, and the note about the running model's maximum. */
    fun render(status: ServerStatusSnapshot) {
        etContextSize.isActivated = contextSizeInvalid
        tvContextSizeReason.text = activity.getString(R.string.context_size_invalid)
        tvContextSizeReason.visibility = if (contextSizeInvalid) View.VISIBLE else View.GONE
        renderContext(status)
    }

    /**
     * Checks the context size in the box for a start: marks the box invalid or valid, and returns the size to store
     * (0 = the model's default), or null when the box holds no valid size.
     */
    fun contextSizeForStart(): Int? {
        val stored = ContextSizeInput.toStored(ContextSizeInput.parse(etContextSize.text.toString()))
        contextSizeInvalid = stored == null
        return stored
    }

    /** The backend chosen on this tab (CPU, GPU or NPU): what a start would try. */
    fun chosenBackend(): String = backendName(rgBackend.checkedRadioButtonId)

    /** Saves the settings on screen with [contextTokens] (the checked context size) and puts them in the start [intent]. */
    fun fillStartIntent(intent: Intent, contextTokens: Int) {
        val selectedBackend = backendName(rgBackend.checkedRadioButtonId)

        val contextSize = contextTokens
        val speculative = speculativeOption(rgSpeculative.checkedRadioButtonId)
        val vision = encoderOption(rgVisionBackend.checkedRadioButtonId, R.id.rb_vision_cpu, R.id.rb_vision_gpu)
        val audio = encoderOption(rgAudioBackend.checkedRadioButtonId, R.id.rb_audio_cpu, R.id.rb_audio_gpu)
        activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).edit {
            putInt(KEY_CONTEXT_SIZE, contextSize)
            putString(KEY_SPECULATIVE, speculative.name)
            putString(KEY_VISION_BACKEND, vision.name)
            putString(KEY_AUDIO_BACKEND, audio.name)
        }

        intent.apply {
            putExtra(InferenceService.EXTRA_BACKEND, selectedBackend)
            putExtra(InferenceService.EXTRA_MAX_NUM_TOKENS, contextSize)
            putExtra(InferenceService.EXTRA_SPECULATIVE_DECODING, speculative.name)
            putExtra(InferenceService.EXTRA_VISION_BACKEND, vision.name)
            putExtra(InferenceService.EXTRA_AUDIO_BACKEND, audio.name)
        }
    }

    /** Settings apply at once (rule book 7.7): each change is saved as it is made, with "Saving" then "Saved". */
    private fun setUpSettingsListeners() {
        rgBackend.setOnCheckedChangeListener { _, id -> saveSetting { putString(KEY_BACKEND, backendName(id)) } }
        rgSpeculative.setOnCheckedChangeListener { _, id -> saveSetting { putString(KEY_SPECULATIVE, speculativeOption(id).name) } }
        rgVisionBackend.setOnCheckedChangeListener { _, id ->
            saveSetting { putString(KEY_VISION_BACKEND, encoderOption(id, R.id.rb_vision_cpu, R.id.rb_vision_gpu).name) }
        }
        rgAudioBackend.setOnCheckedChangeListener { _, id ->
            saveSetting { putString(KEY_AUDIO_BACKEND, encoderOption(id, R.id.rb_audio_cpu, R.id.rb_audio_gpu).name) }
        }
        // The note about the running model's maximum follows the text as it is typed; the box itself is checked below.
        etContextSize.doAfterTextChanged { renderContext(ServerStatusStore.current) }
        // Checked when the person leaves the box or presses Done, never while they type.
        etContextSize.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commitContextSize() }
        etContextSize.setOnEditorActionListener { view, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            view.clearFocus()
            WindowCompat.getInsetsController(activity.window, view).hide(WindowInsetsCompat.Type.ime())
            true
        }
    }

    private fun commitContextSize() {
        val stored = ContextSizeInput.toStored(ContextSizeInput.parse(etContextSize.text.toString()))
        contextSizeInvalid = stored == null
        host.render()
        if (stored != null) saveSetting { putInt(KEY_CONTEXT_SIZE, stored) }
    }

    /**
     * Writes one setting. "Saving" shows while the write is made; "Saved" once SharedPreferences holds it (the disk write
     * finishes before the activity pauses). A running server reads settings when it starts, so the page says so.
     */
    private fun saveSetting(write: SharedPreferences.Editor.() -> Unit) {
        tvSettingsState.text = activity.getString(R.string.settings_saving)
        activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).edit { write() }
        val running = ServerStatusStore.current.kind.let { it == ServerStatus.STARTING || it == ServerStatus.READY }
        tvSettingsState.post {
            tvSettingsState.text = activity.getString(R.string.settings_saved)
            tvSettingsNote.visibility = if (running) View.VISIBLE else View.GONE
        }
    }

    /** The note about the running model's maximum for the size in the box (decided in [ContextSizeInput.noteFor]). */
    private fun renderContext(status: ServerStatusSnapshot) {
        val note = ContextSizeInput.noteFor(etContextSize.text.toString(), ContextPanel.noteReading(status))
        tvContextSizeNote.visibility = if (note == null) View.GONE else View.VISIBLE
        if (note != null) {
            val res = if (note.fit == ContextFit.ABOVE_DYNAMIC) R.string.context_note_dynamic else R.string.context_note_clamped
            tvContextSizeNote.text = activity.getString(res, note.modelId, note.declared)
        }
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
        private const val KEY_CONTEXT_SIZE = "context_size"
        private const val KEY_SPECULATIVE = "speculative_decoding"
        private const val KEY_VISION_BACKEND = "vision_backend"
        private const val KEY_AUDIO_BACKEND = "audio_backend"
        private const val KEY_BACKEND = "backend"
        private const val BACKEND_CPU = "CPU"
        private const val BACKEND_GPU = "GPU"
        private const val BACKEND_NPU = "NPU"
    }
}
