package com.aanand.edgeaicore

import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.animation.AnimationUtils
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import dev.architanand.console.views.R as ConsoleR

/**
 * The Tests and logs fold on the Server page: the model to test, its tests (the chat model's six or the embedding model's six),
 * trying a context size, the microphone card or notice and the user-visible log. The tests call the app's own server over HTTP like
 * any client, each naming the model chosen in the drop-down ([TestsPolicy] decides which, and which tests it can take). Applies only
 * the [Controls] [render] is handed; [MainActivity.render] decides them. Opening or shutting the fold is reported to
 * [onFoldOpenChanged] (the tab becomes a reading screen while it is open).
 */
class TestsAndLogs(
    private val host: TabHost,
    private val tokens: TokensTab,
    private val selectImageLauncher: ActivityResultLauncher<Intent>,
    private val requestPermissionLauncher: ActivityResultLauncher<String>,
    private val onFoldOpenChanged: (Boolean) -> Unit,
) {
    private val activity = host.activity
    private val foldHeader: View = activity.findViewById(R.id.fold_diagnostics)
    private val foldBody: View = activity.findViewById(R.id.fold_diagnostics_body)
    private val foldChevron: View = activity.findViewById(R.id.iv_fold_chevron)
    private val btnTestInference: MaterialButton = activity.findViewById(R.id.btn_test_inference)
    private val btnTestVision: MaterialButton = activity.findViewById(R.id.btn_test_vision)
    private val btnTestAudio: MaterialButton = activity.findViewById(R.id.btn_test_audio)
    private val btnTestMultiTurn: MaterialButton = activity.findViewById(R.id.btn_test_multiturn)
    private val btnTestHealth: MaterialButton = activity.findViewById(R.id.btn_test_health)
    private val btnTestLoad: MaterialButton = activity.findViewById(R.id.btn_test_load)
    private val btnEmbedText: MaterialButton = activity.findViewById(R.id.btn_embed_text)
    private val btnEmbedImage: MaterialButton = activity.findViewById(R.id.btn_embed_image)
    private val btnEmbedAudio: MaterialButton = activity.findViewById(R.id.btn_embed_audio)
    private val btnEmbedHealth: MaterialButton = activity.findViewById(R.id.btn_embed_health)
    private val btnEmbedLoad: MaterialButton = activity.findViewById(R.id.btn_embed_load)
    private val btnEmbedList: MaterialButton = activity.findViewById(R.id.btn_embed_list)
    private val btnProbeContext: MaterialButton = activity.findViewById(R.id.btn_probe_context)
    private val etProbeContext: EditText = activity.findViewById(R.id.et_probe_context)
    private val tvTestsReason: TextView = activity.findViewById(R.id.tv_tests_reason)
    private val tvProbeReason: TextView = activity.findViewById(R.id.tv_probe_reason)
    private val tvProbeSizeReason: TextView = activity.findViewById(R.id.tv_probe_size_reason)
    private val gridChat: View = activity.findViewById(R.id.grid_chat_tests)
    private val gridEmbedding: View = activity.findViewById(R.id.grid_embedding_tests)
    private val groupProbe: View = activity.findViewById(R.id.group_probe)
    private val labelTestModel: View = activity.findViewById(R.id.tv_test_model_label)
    private val dropdownTestModel: DropdownView = activity.findViewById(R.id.dropdown_test_model)
    private val cardExplainMic: View = activity.findViewById(R.id.card_explain_mic)
    private val noticeMic: View = activity.findViewById(R.id.notice_mic)
    private val tvLogs: TextView = activity.findViewById(R.id.tv_logs)
    /** Each task's buttons: Check health and Check load have one in each grid. */
    private val testButtons: Map<BusyTask, List<MaterialButton>> = mapOf(
        BusyTask.TEST_INFERENCE to listOf(btnTestInference), BusyTask.TEST_MULTI_TURN to listOf(btnTestMultiTurn),
        BusyTask.TEST_VISION to listOf(btnTestVision), BusyTask.TEST_AUDIO to listOf(btnTestAudio),
        BusyTask.TEST_HEALTH to listOf(btnTestHealth, btnEmbedHealth), BusyTask.TEST_LOAD to listOf(btnTestLoad, btnEmbedLoad),
        BusyTask.TEST_EMBED_TEXT to listOf(btnEmbedText), BusyTask.TEST_EMBED_IMAGE to listOf(btnEmbedImage),
        BusyTask.TEST_EMBED_AUDIO to listOf(btnEmbedAudio), BusyTask.TEST_LIST_MODELS to listOf(btnEmbedList),
        BusyTask.PROBE_CONTEXT to listOf(btnProbeContext),
    )
    private val labels = testButtons.values.flatten().associateWith { it.text }
    private val gson = Gson()
    /** Owns every request and recording this tab starts; [destroy] cancels it with the activity. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** The requests in flight, so [destroy] can close their connections (a blocking read does not see the cancel). */
    private val connections: MutableSet<HttpURLConnection> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    private val registry = ModelRegistry.getInstance(activity)
    private val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The model the person picked for the tests (kept across restarts); null until one is picked, when [TestsPolicy.choose] decides. */
    private var storedModelId: String? = prefs.getString(KEY_TEST_MODEL, null)
    private var shownOptions: List<DropdownOption>? = null
    private var shownChosenId: String? = null

    /** The last probe result already written to the log, so a result that arrived while paused is logged once. */
    private var loggedProbe: ContextProbeResult? = null
    private var micCardShown = false
    private var micAwaiting = false
    /** The microphone was refused; the notice stays until it is allowed. */
    private var micRefused = false
    /** The last Try this size was pressed with a size that is not a whole number above 0; cleared by editing the box. */
    private var probeSizeInvalid = false
    private var audioFile: File? = null
    @Volatile private var isRecording = false
    private var recordingJob: Job? = null

    /** A recording asked for: which model and which test it is for. Set at the tap, kept across the permission card and a turn of the screen. */
    private data class AudioRequest(val embedding: Boolean, val model: String) {
        val task: BusyTask get() = if (embedding) BusyTask.TEST_EMBED_AUDIO else BusyTask.TEST_AUDIO
        val seconds: Int get() = TestsPolicy.audioSeconds(embedding)
    }
    private var audioRequest: AudioRequest? = null

    /** The model the vision test was started on, kept while the picker is open. */
    private var visionModel: String? = null

    /** The vectors of the last Embed text and Embed image, with the model each came from, for the "alike" line. Never logged. */
    private var textVector: Pair<String, EmbeddingReading>? = null
    private var imageVector: Pair<String, EmbeddingReading>? = null

    /** Whether the fold is open (kept across recreation). */
    val isFoldOpen: Boolean get() = foldBody.isVisible

    init {
        foldHeader.setOnClickListener { setFoldOpen(!foldBody.isVisible, animate = true) }
    }

    /** The activity is going: ends the recording, cancels the coroutines and closes the connections of the requests still running (the server then cancels their generations). */
    fun destroy() {
        isRecording = false
        scope.cancel()
        connections.forEach { it.disconnect() }
    }

    /** The model the tests run against, as the policy sees it; [MainActivity.render] hands it to [ControlsPolicy]. */
    fun testModel(entries: List<ModelEntry>): TestModel? = TestsPolicy.model(entries, TestsPolicy.choose(entries, storedModelId))

    /** The id of the chosen model when it is of [kind], else null. */
    private fun chosenId(kind: EntryKind): String? =
        TestsPolicy.choose(registry.snapshot(), storedModelId)?.takeIf { it.kind == kind }?.id

    /** Listens for the test and probe buttons. */
    fun restore() {
        btnTestInference.setOnClickListener { chosenId(EntryKind.CHAT)?.let(::runTestInference) }

        btnTestVision.setOnClickListener {
            visionModel = chosenId(EntryKind.CHAT) ?: return@setOnClickListener
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            selectImageLauncher.launch(intent)
        }

        btnTestAudio.setOnClickListener { chosenId(EntryKind.CHAT)?.let { askForAudio(AudioRequest(embedding = false, model = it)) } }
        btnEmbedAudio.setOnClickListener { chosenId(EntryKind.EMBEDDING)?.let { askForAudio(AudioRequest(embedding = true, model = it)) } }

        btnTestMultiTurn.setOnClickListener { chosenId(EntryKind.CHAT)?.let(::runTestMultiTurn) }
        btnEmbedText.setOnClickListener { chosenId(EntryKind.EMBEDDING)?.let(::runEmbedText) }
        btnEmbedImage.setOnClickListener { chosenId(EntryKind.EMBEDDING)?.let(::runEmbedImage) }
        btnEmbedList.setOnClickListener { runListModels() }
        for (button in listOf(btnTestHealth, btnEmbedHealth)) button.setOnClickListener { runCheckHealth() }
        for (button in listOf(btnTestLoad, btnEmbedLoad)) button.setOnClickListener { runCheckLoad() }

        btnProbeContext.setOnClickListener { startProbe() }
        etProbeContext.doAfterTextChanged {
            if (probeSizeInvalid) {
                probeSizeInvalid = false
                host.render()
            }
        }
    }

    /** Keeps the microphone card and notice, and what an audio or image test was started on, across recreation (a turn of the screen, day to night). */
    fun saveState(out: Bundle) {
        out.putBoolean(STATE_MIC_CARD, micCardShown)
        out.putBoolean(STATE_MIC_REFUSED, micRefused)
        audioRequest?.let {
            out.putString(STATE_AUDIO_MODEL, it.model)
            out.putBoolean(STATE_AUDIO_EMBEDDING, it.embedding)
        }
        visionModel?.let { out.putString(STATE_VISION_MODEL, it) }
    }

    /** Brings back what [saveState] kept; call before the first render. */
    fun restoreState(saved: Bundle?) {
        if (saved == null) return
        micCardShown = saved.getBoolean(STATE_MIC_CARD)
        micRefused = saved.getBoolean(STATE_MIC_REFUSED)
        saved.getString(STATE_AUDIO_MODEL)?.let { audioRequest = AudioRequest(saved.getBoolean(STATE_AUDIO_EMBEDDING), it) }
        visionModel = saved.getString(STATE_VISION_MODEL)
    }

    /** The model drop-down, the grid of the chosen model's kind, the test buttons with their busy labels, the reason lines, a bad size and the microphone card or notice. */
    fun render(c: Controls) {
        renderModelPick()
        gridChat.visibility = if (c.embeddingTests) View.GONE else View.VISIBLE
        gridEmbedding.visibility = if (c.embeddingTests) View.VISIBLE else View.GONE
        groupProbe.visibility = if (c.probeShown) View.VISIBLE else View.GONE
        for ((task, buttons) in testButtons) {
            val state = c.tests.getValue(task)
            val busyLabel = when {
                (task == BusyTask.TEST_AUDIO || task == BusyTask.TEST_EMBED_AUDIO) && isRecording -> R.string.busy_recording
                task == BusyTask.PROBE_CONTEXT -> R.string.busy_trying
                else -> R.string.busy_running
            }
            for (button in buttons) {
                button.isEnabled = state.enabled
                host.ui.setBusy(button, state.busy, labels.getValue(button), activity.getString(busyLabel))
            }
        }
        host.showReason(tvTestsReason, c.testsReason)
        host.showReason(tvProbeReason, c.probeReason)
        etProbeContext.isActivated = probeSizeInvalid
        tvProbeSizeReason.visibility = if (probeSizeInvalid) View.VISIBLE else View.GONE
        renderMic()
    }

    /**
     * Binds the drop-down to every model of the registry, the chosen one resolved by [TestsPolicy.choose] (never the raw saved id, so a
     * removed model leaves a real choice). It is rebound only when an option or the choice changed, and an open sheet is closed first,
     * since its rows are a snapshot.
     */
    private fun renderModelPick() {
        val entries = registry.snapshot()
        val shown = entries.isNotEmpty()
        labelTestModel.visibility = if (shown) View.VISIBLE else View.GONE
        dropdownTestModel.visibility = if (shown) View.VISIBLE else View.GONE
        val chosen = TestsPolicy.choose(entries, storedModelId)
        // Chat models first, then embedding models, as the Models tab and the model list order them (stable within a kind).
        val options = entries.sortedBy { it.kind != EntryKind.CHAT }.map { entry ->
            val kind = activity.getString(if (entry.kind == EntryKind.CHAT) R.string.kind_chat else R.string.kind_embedding)
            DropdownOption(
                id = entry.id, title = entry.id,
                detail = activity.getString(R.string.pick_detail, kind, ModelCopyFigures.size(entry.sizeBytes)),
                short = kind,
                icon = if (entry.kind == EntryKind.CHAT) R.drawable.ic_kind_chat else R.drawable.ic_kind_embedding,
                state = TestsPolicy.optionState(entry.state),
            )
        }
        // A microphone card asked for a model that is no longer the one to test (picked away, or removed): it goes.
        if (micCardShown && !micAwaiting && audioRequest?.model != chosen?.id) {
            micCardShown = false
            audioRequest = null
        }
        if (options == shownOptions && chosen?.id == shownChosenId) return
        shownOptions = options
        shownChosenId = chosen?.id
        dropdownTestModel.close()
        dropdownTestModel.bind(activity.getString(R.string.label_test_model), options, chosen?.id) { picked ->
            storedModelId = picked.id
            prefs.edit { putString(KEY_TEST_MODEL, picked.id) }
            host.render()
        }
    }
    /** Opens or shuts the fold; the chevron turns (moving only when [animate] and animations are on) and its state is spoken. */
    fun setFoldOpen(open: Boolean, animate: Boolean) {
        foldBody.visibility = if (open) View.VISIBLE else View.GONE
        val angle = if (open) activity.resources.getInteger(R.integer.fold_chevron_open_degrees).toFloat() else 0f
        foldChevron.animate().cancel()
        if (animate && ValueAnimator.areAnimatorsEnabled()) {
            foldChevron.animate().rotation(angle)
                .setDuration(activity.resources.getInteger(ConsoleR.integer.console_time_base).toLong())
                .setInterpolator(AnimationUtils.loadInterpolator(activity, R.interpolator.ease_spring))
                .start()
        } else {
            foldChevron.rotation = angle
        }
        ViewCompat.setStateDescription(foldHeader, activity.getString(if (open) R.string.state_expanded else R.string.state_collapsed))
        onFoldOpenChanged(open)
    }

    /** Writes the last probe result to the log once. */
    fun logProbeResult() {
        val result = ContextProbeStore.last ?: return
        if (result === loggedProbe) return
        loggedProbe = result
        val requested = result.requested
        // A line that counts tokens agrees with the size tried ("Tried 1 token", "Tried 8,192 tokens").
        fun tried(id: Int, vararg args: Any?) = activity.resources.getQuantityString(id, requested, requested, *args)
        val line = when (result.outcome) {
            ProbeOutcome.LOADED -> if (result.clamped) {
                tried(R.plurals.log_probe_clamped, result.effective, result.loadSeconds, result.backend, result.pssMb, result.deltaMb)
            } else {
                tried(R.plurals.log_probe_loaded, result.loadSeconds, result.backend, result.pssMb, result.deltaMb)
            }
            ProbeOutcome.FAILED -> tried(if (result.restored) R.plurals.log_probe_failed else R.plurals.log_probe_not_restored)
            ProbeOutcome.FAILED_TIMEOUT -> tried(if (result.restored) R.plurals.log_probe_timeout else R.plurals.log_probe_not_restored)
            ProbeOutcome.REFUSED_BUSY -> activity.getString(R.string.log_probe_busy)
            ProbeOutcome.REFUSED_NO_MODEL -> activity.getString(R.string.log_probe_no_model)
            ProbeOutcome.KILLED -> tried(R.plurals.log_probe_killed)
        }
        appendLog(line)
    }

    /** Adds a line to the user-visible log, or with [newLine] false, text on its last line. Main thread. */
    fun appendLog(msg: String, newLine: Boolean = true) {
        if (newLine && tvLogs.text.isNotEmpty()) tvLogs.append(System.lineSeparator())
        tvLogs.append(msg)
    }

    /** The image the person picked for the vision test. */
    fun onImagePicked(uri: Uri) {
        val model = visionModel ?: return
        visionModel = null
        runTestVision(uri, model)
    }

    /** Android's answer to the microphone request; the caller redraws. A refusal leaves the notice in the card's place. */
    fun onMicrophoneAnswer(isGranted: Boolean) {
        micAwaiting = false
        micCardShown = false
        micRefused = !isGranted
        if (isGranted) {
            audioRequest?.let(::startAudioRecording)
        } else {
            audioRequest = null
            appendLog(activity.getString(R.string.log_mic_denied))
        }
    }

    /** The microphone's card or notice ([ExplainCardPolicy.mic]); the permission is read on every render, so on resume too. */
    private fun renderMic() {
        val granted = ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            micRefused = false
            micCardShown = false
        }
        val prompt = ExplainCardPolicy.mic(micCardShown, micRefused, granted)
        if (prompt != MicPrompt.CARD) cardExplainMic.visibility = View.GONE
        if (prompt != MicPrompt.NOTICE) host.ui.hideNotice(noticeMic)
        when (prompt) {
            MicPrompt.NONE -> Unit
            MicPrompt.NOTICE -> host.ui.showNotice(
                noticeMic, activity.getString(R.string.microphone_off), NoticeKind.WARN, activity.getString(R.string.open_settings),
            ) { openAppSettings() }
            MicPrompt.CARD -> bindMicCard()
        }
    }

    /** The app's own page in system settings, where the microphone can be turned on. */
    private fun openAppSettings() {
        try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri()))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No screen for the app's settings", e)
        }
    }

    private fun bindMicCard() {
        // The card names the length of the test that asked; with no request there is nothing to say, so no card.
        val request = audioRequest ?: run {
            micCardShown = false
            cardExplainMic.visibility = View.GONE
            return
        }
        host.ui.bindExplainCard(
            cardExplainMic, activity.getString(R.string.explain_microphone_title),
            activity.getString(R.string.explain_microphone_body, request.seconds),
            activity.getString(R.string.explain_microphone_allow), !micAwaiting,
            onAllow = {
                micAwaiting = true
                host.render()
                requestPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
            },
            onNotNow = {
                micCardShown = false
                audioRequest = null
                host.render()
            },
        )
    }

    /**
     * Claims the probe slot and asks the service to probe the size in the box; the claim makes the button busy at once and
     * the service finishes it. An empty or invalid box sends nothing (an empty box would mean the model's default) and shows
     * the red line under the box until it is edited.
     */
    private fun startProbe() {
        val size = (ContextSizeInput.parse(etProbeContext.text.toString()) as? ContextSizeInput.Tokens)?.count
        probeSizeInvalid = size == null
        if (size == null) {
            host.render()
            return
        }
        val claim = ContextProbeStore.tryBegin(size) ?: return
        host.render()
        val intent = Intent(activity, InferenceService::class.java).apply {
            action = InferenceService.ACTION_PROBE_CONTEXT
            putExtra(InferenceService.EXTRA_PROBE_TOKENS, size)
            putExtra(InferenceService.EXTRA_PROBE_CLAIM, claim)
        }
        try {
            ContextCompat.startForegroundService(activity, intent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the context probe", e)
            ContextProbeStore.abandon(claim)
            host.ui.brief(activity.getString(R.string.probe_start_failed))
            host.render()
        }
    }

    /** A press on an audio test: record at once with the microphone allowed, else explain first (the system prompt comes only from the card's allow button). */
    private fun askForAudio(request: AudioRequest) {
        if (isRecording) return
        audioRequest = request
        if (ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startAudioRecording(request)
        } else {
            micCardShown = true
            host.render()
        }
    }

    private fun startAudioRecording(request: AudioRequest) {
        if (isRecording) return
        isRecording = true
        audioRequest = request
        // The audio test stays busy through the recording and the request; every exit below ends it.
        host.startBusy(request.task)
        appendLog(activity.getString(R.string.log_recording_seconds, request.seconds))

        try {
            val file = File(activity.cacheDir, "test_audio.wav")
            audioFile = file
            val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)

            if (ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                appendLog(activity.getString(R.string.log_mic_missing))
                isRecording = false
                host.endBusy(request.task)
                return
            }

            val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT, bufferSize)

            recordingJob = scope.launch {
                try {
                    val data = ByteArray(bufferSize)
                    FileOutputStream(file).use { output ->
                        // Leave space for 44-byte WAV header
                        output.write(ByteArray(44))

                        recorder.startRecording()
                        val startTime = System.currentTimeMillis()

                        while (isRecording && System.currentTimeMillis() - startTime < request.seconds * 1000L) {
                            val read = recorder.read(data, 0, data.size)
                            if (read > 0) {
                                output.write(data, 0, read)
                            }
                        }

                        recorder.stop()
                    }

                    // Add WAV header
                    addWavHeader(file)

                    withContext(Dispatchers.Main) {
                        stopAudioRecording(request)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Recording failed", e)
                    withContext(Dispatchers.Main) {
                        isRecording = false
                        appendLog(activity.getString(R.string.log_recording_failed, e.message))
                        host.endBusy(request.task)
                    }
                } finally {
                    recorder.release()
                }
            }

        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            isRecording = false
            appendLog(activity.getString(R.string.log_recording_failed, e.message))
            host.endBusy(request.task)
        }
    }

    private fun addWavHeader(file: File) {
         // (WAV Header generation code omitted for brevity as it was already correct, just keeping it same)
         val totalAudioLen = file.length() - 44
        val totalDataLen = totalAudioLen + 36
        val sampleRate = SAMPLE_RATE.toLong()
        val channels = 1
        val byteRate = 16 * sampleRate * channels / 8

        val header = ByteArray(44)
        header[0] = 'R'.code.toByte() // RIFF/WAV header
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        header[4] = (totalDataLen and 0xff).toByte()
        header[5] = (totalDataLen shr 8 and 0xff).toByte()
        header[6] = (totalDataLen shr 16 and 0xff).toByte()
        header[7] = (totalDataLen shr 24 and 0xff).toByte()
        header[8] = 'W'.code.toByte()
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte() // 'fmt ' chunk
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()
        header[16] = 16 // 4 bytes: size of 'fmt ' chunk
        header[17] = 0
        header[18] = 0
        header[19] = 0
        header[20] = 1 // format = 1 (PCM)
        header[21] = 0
        header[22] = channels.toByte()
        header[23] = 0
        header[24] = (sampleRate and 0xff).toByte()
        header[25] = (sampleRate shr 8 and 0xff).toByte()
        header[26] = (sampleRate shr 16 and 0xff).toByte()
        header[27] = (sampleRate shr 24 and 0xff).toByte()
        header[28] = (byteRate and 0xff).toByte()
        header[29] = (byteRate shr 8 and 0xff).toByte()
        header[30] = (byteRate shr 16 and 0xff).toByte()
        header[31] = (byteRate shr 24 and 0xff).toByte()
        header[32] = (1 * 16 / 8).toByte() // block align
        header[33] = 0
        header[34] = 16 // bits per sample
        header[35] = 0
        header[36] = 'd'.code.toByte()
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()
        header[40] = (totalAudioLen and 0xff).toByte()
        header[41] = (totalAudioLen shr 8 and 0xff).toByte()
        header[42] = (totalAudioLen shr 16 and 0xff).toByte()
        header[43] = (totalAudioLen shr 24 and 0xff).toByte()

        val raf = java.io.RandomAccessFile(file, "rw")
        raf.seek(0)
        raf.write(header)
        raf.close()
    }

    private fun stopAudioRecording(request: AudioRequest) {
        isRecording = false
        audioRequest = null
        appendLog(activity.getString(R.string.log_recording_done))
        if (request.embedding) runEmbedAudio(request) else runTestAudio(request)
    }

    private fun runTestAudio(request: AudioRequest) {
        val file = audioFile ?: run {
            host.endBusy(request.task)
            return
        }
        val token = tokens.getOrGenerateToken()
        host.render()

        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_audio)))
        scope.launch {
            try {
                val audio = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                val req = TestRequests.audio(request.model, activity.getString(R.string.test_prompt_audio), audio)

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_assistant))
                }

                performStreamingChatRequest(req, token) { chunk ->
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_finished, activity.getString(R.string.test_audio)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_failed, activity.getString(R.string.test_audio), e.message))
                }
            } finally {
                file.delete()
                host.endBusy(request.task)
            }
        }
    }

    /** Embed audio: the recording as one `input_audio` item. */
    private fun runEmbedAudio(request: AudioRequest) {
        val file = audioFile ?: run {
            host.endBusy(request.task)
            return
        }
        val token = tokens.getOrGenerateToken()
        host.render()
        val label = activity.getString(R.string.test_embed_audio)
        scope.launch {
            try {
                val audio = android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                val line = embeddingRequest(TestRequests.embedAudio(request.model, audio), token) { reading, millis ->
                    reading.logLine(activity.resources.getQuantityText(R.plurals.log_embed_part, reading.count).toString(), label, millis)
                } ?: activity.getString(R.string.log_embed_unreadable, label)
                withContext(Dispatchers.Main) { appendLog(line) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { appendLog(activity.getString(R.string.log_test_failed, label, e.message)) }
            } finally {
                file.delete()
                host.endBusy(request.task)
            }
        }
    }

    private fun runTestVision(imageUri: Uri, model: String) {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_VISION)
        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_vision)))

        scope.launch {
            try {
                // Encode image
                val base64Image = getBase64EncodedImage(imageUri)
                if (base64Image == null) {
                    withContext(Dispatchers.Main) {
                         appendLog(activity.getString(R.string.log_image_unreadable))
                    }
                    return@launch
                }

                val mime = activity.contentResolver.getType(imageUri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
                val req = TestRequests.vision(model, activity.getString(R.string.test_prompt_image), base64Image, mime)

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_assistant))
                }

                performStreamingChatRequest(req, token) { chunk ->
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_finished, activity.getString(R.string.test_vision)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                 withContext(Dispatchers.Main) {
                     appendLog(activity.getString(R.string.log_test_failed, activity.getString(R.string.test_vision), e.message))
                 }
            } finally {
                host.endBusy(BusyTask.TEST_VISION)
            }
        }
    }

    private fun getBase64EncodedImage(uri: Uri): String? {
        return try {
            activity.contentResolver.openInputStream(uri)?.use { input ->
                val bytes = input.readBytes()
                android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error encoding image", e)
            null
        }
    }

    private fun runTestInference(model: String) {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_INFERENCE)
        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_inference)))

        scope.launch {
            try {
                val prompt = activity.getString(R.string.test_prompt_hello)
                val req = TestRequests.chat(model, listOf(TestRequests.userText(prompt)))

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_user, prompt))
                    appendLog(activity.getString(R.string.log_assistant))
                }

                performStreamingChatRequest(req, token) { chunk ->
                    activity.runOnUiThread {
                        appendLog(chunk, newLine = false)
                    }
                }

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_finished, activity.getString(R.string.test_inference)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                 withContext(Dispatchers.Main) {
                     appendLog(activity.getString(R.string.log_test_failed, activity.getString(R.string.test_inference), e.message))
                 }
            } finally {
                host.endBusy(BusyTask.TEST_INFERENCE)
            }
        }
    }

    private fun runTestMultiTurn(model: String) {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_MULTI_TURN)
        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_multiturn)))

        scope.launch {
            try {
                // Turn 1
                val firstPrompt = activity.getString(R.string.test_prompt_first)
                val messages = mutableListOf(TestRequests.userText(firstPrompt))
                var req = TestRequests.chat(model, messages)

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_user, firstPrompt))
                    appendLog(activity.getString(R.string.log_assistant))
                }

                var reply1 = ""
                performStreamingChatRequest(req, token) { chunk ->
                    reply1 += chunk
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }
                messages.add(ChatMessage("assistant", com.google.gson.JsonPrimitive(reply1)))

                // Turn 2
                delay(1000)
                // Ask about the first message explicitly: "What did I just ask?" is read by
                // small models (Gemma 4 E2B) as the current question.
                val turn2Prompt = activity.getString(R.string.test_prompt_second)
                messages.add(TestRequests.userText(turn2Prompt))
                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_user, turn2Prompt))
                    appendLog(activity.getString(R.string.log_assistant))
                }

                req = TestRequests.chat(model, messages)
                var reply2 = ""
                performStreamingChatRequest(req, token) { chunk ->
                    reply2 += chunk
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_finished, activity.getString(R.string.test_multiturn)))
                }

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { appendLog(activity.getString(R.string.log_test_failed, activity.getString(R.string.test_multiturn), e.message)) }
            } finally {
                host.endBusy(BusyTask.TEST_MULTI_TURN)
            }
        }
    }

    /** Check health: the server's status and the models ready (the registry holds the count, which the server reads too). */
    private fun runCheckHealth() {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_HEALTH)
        scope.launch {
            try {
                val result = performGetRequest("${MainActivity.SERVER_ADDRESS}/v1/health", token)
                withContext(Dispatchers.Main) {
                    val ready = registry.snapshot().count { it.state == EntryState.READY }
                    val withModels = activity.resources.getQuantityText(R.plurals.log_health, ready).toString()
                    appendLog(HealthReading.logLine(result, ready, withModels, activity.getString(R.string.log_health_status)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_health_failed, e.message))
                }
            } finally {
                host.endBusy(BusyTask.TEST_HEALTH)
            }
        }
    }

    /** Check load: the requests running in all and for each model. */
    private fun runCheckLoad() {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_LOAD)
        scope.launch {
            try {
                val result = performGetRequest("${MainActivity.SERVER_ADDRESS}/v1/load", token)
                withContext(Dispatchers.Main) {
                    appendLog(LoadReading.logLine(
                        result, activity.getString(R.string.log_load), activity.getString(R.string.log_load_total),
                        activity.getString(R.string.log_load_unreadable)
                    ))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_load_failed, e.message))
                }
            } finally {
                host.endBusy(BusyTask.TEST_LOAD)
            }
        }
    }

    /** List models: what `GET /v1/models` answers, as "id (kind)". */
    private fun runListModels() {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_LIST_MODELS)
        scope.launch {
            try {
                val result = performGetRequest("${MainActivity.SERVER_ADDRESS}/v1/models", token)
                withContext(Dispatchers.Main) {
                    appendLog(ModelListReading.logLine(
                        result, activity.getString(R.string.log_list_models), activity.getString(R.string.log_list_none),
                        activity.resources.getQuantityText(R.plurals.log_list_unreadable, result.toByteArray().size).toString(),
                    ))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { appendLog(activity.getString(R.string.log_list_failed, e.message)) }
            } finally {
                host.endBusy(BusyTask.TEST_LIST_MODELS)
            }
        }
    }

    /** Embed text: a fixed sentence; then, if Embed image already ran on this model, how alike the two are. */
    private fun runEmbedText(model: String) {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_EMBED_TEXT)
        val label = activity.getString(R.string.test_embed_text)
        scope.launch {
            try {
                var reading: EmbeddingReading? = null
                val line = embeddingRequest(TestRequests.embedText(model, activity.getString(R.string.test_embed_sentence)), token) { r, millis ->
                    reading = r
                    r.logLine(activity.resources.getQuantityText(R.plurals.log_embed_text, r.count).toString(), model, millis)
                } ?: activity.getString(R.string.log_embed_unreadable, label)
                withContext(Dispatchers.Main) {
                    appendLog(line)
                    reading?.let {
                        textVector = model to it
                        logAlike(model)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { appendLog(activity.getString(R.string.log_test_failed, label, e.message)) }
            } finally {
                host.endBusy(BusyTask.TEST_EMBED_TEXT)
            }
        }
    }

    /** Embed image: the picture the app carries (`res/raw/test_image.png`); then, if Embed text already ran on this model, how alike the two are. */
    private fun runEmbedImage(model: String) {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_EMBED_IMAGE)
        val label = activity.getString(R.string.test_embed_image)
        scope.launch {
            try {
                val png = activity.resources.openRawResource(R.raw.test_image).use { it.readBytes() }
                var reading: EmbeddingReading? = null
                val body = TestRequests.embedImage(model, android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP))
                val line = embeddingRequest(body, token) { r, millis ->
                    reading = r
                    r.logLine(activity.resources.getQuantityText(R.plurals.log_embed_part, r.count).toString(), label, millis)
                } ?: activity.getString(R.string.log_embed_unreadable, label)
                withContext(Dispatchers.Main) {
                    appendLog(line)
                    reading?.let {
                        imageVector = model to it
                        logAlike(model)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { appendLog(activity.getString(R.string.log_test_failed, label, e.message)) }
            } finally {
                host.endBusy(BusyTask.TEST_EMBED_IMAGE)
            }
        }
    }

    /** "Text and image alike: 0.62" once the text and the image of [model] were both embedded. Main thread. */
    private fun logAlike(model: String) {
        val text = textVector?.takeIf { it.first == model }?.second ?: return
        val image = imageVector?.takeIf { it.first == model }?.second ?: return
        val cosine = text.cosine(image) ?: return
        appendLog(EmbeddingReading.alikeLine(activity.getString(R.string.log_alike), cosine))
    }

    /**
     * Sends [body] to `/v1/embeddings` and turns the first vector of the answer into a line with [line] (given the reading and the
     * time the call took); null when the answer holds no vector. Throws on an HTTP error. Off the main thread.
     */
    private fun embeddingRequest(body: String, token: String, line: (EmbeddingReading, Long) -> String): String? {
        val started = System.nanoTime()
        val answer = performPostRequest("${MainActivity.SERVER_ADDRESS}/v1/embeddings", body, token)
        val millis = (System.nanoTime() - started) / 1_000_000
        return EmbeddingReading.parse(answer)?.let { line(it, millis) }
    }

    /** Runs [block] on [conn] while [destroy] can still close it; the connection is closed and forgotten afterwards. */
    private inline fun <T> tracked(conn: HttpURLConnection, block: () -> T): T {
        connections.add(conn)
        // A request that reached here after destroy() found the set must not outlive the activity.
        if (!scope.isActive) conn.disconnect()
        try {
            return block()
        } finally {
            connections.remove(conn)
            conn.disconnect()
        }
    }

    private fun performPostRequest(urlString: String, body: String, token: String): String {
        val conn = URL(urlString).openConnection() as HttpURLConnection
        conn.readTimeout = READ_TIMEOUT_MS
        tracked(conn) {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true
            OutputStreamWriter(conn.outputStream).use { it.write(body) }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_OK) return BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val errorString = try {
                BufferedReader(InputStreamReader(conn.errorStream)).readText()
            } catch (e: Exception) { activity.getString(R.string.log_error_unreadable) }
            throw TestRequestFailed(code, errorString)
        }
    }

    private fun performChatRequest(req: ChatCompletionRequest, token: String): ChatCompletionResponse {
        val url = URL("${MainActivity.SERVER_ADDRESS}/v1/chat/completions")
        val conn = url.openConnection() as HttpURLConnection
        conn.readTimeout = READ_TIMEOUT_MS
        tracked(conn) {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true

            val jsonInput = gson.toJson(req)
            OutputStreamWriter(conn.outputStream).use { it.write(jsonInput) }

            val responseCode = conn.responseCode
            if (responseCode == HttpURLConnection.HTTP_OK) {
                val responseString = BufferedReader(InputStreamReader(conn.inputStream)).readText()
                return gson.fromJson(responseString, ChatCompletionResponse::class.java)
            } else {
                val errorString = try {
                     BufferedReader(InputStreamReader(conn.errorStream)).readText()
                } catch (e: Exception) { activity.getString(R.string.log_error_unreadable) }
                throw Exception("HTTP $responseCode: $errorString")
            }
        }
    }

    private fun performStreamingChatRequest(req: ChatCompletionRequest, token: String, onChunk: (String) -> Unit) {
        val url = URL("${MainActivity.SERVER_ADDRESS}/v1/chat/completions")
        val conn = url.openConnection() as HttpURLConnection
        conn.readTimeout = READ_TIMEOUT_MS
        tracked(conn) {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true

            val jsonInput = gson.toJson(req)
            OutputStreamWriter(conn.outputStream).use { it.write(jsonInput) }

            val responseCode = conn.responseCode
            if (responseCode == HttpURLConnection.HTTP_OK) {
                BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val currentLine = line ?: continue
                        if (currentLine.startsWith("data: ")) {
                            val data = currentLine.substring(6)
                            if (data == "[DONE]") break

                            try {
                                val chunk = gson.fromJson(data, ChatCompletionChunk::class.java)
                                val content = chunk.choices.firstOrNull()?.delta?.content
                                if (!content.isNullOrEmpty()) {
                                    onChunk(content)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.e(TAG, "Error parsing chunk", e)
                            }
                        }
                    }
                }
            } else {
                val errorString = try {
                     BufferedReader(InputStreamReader(conn.errorStream)).readText()
                } catch (e: Exception) { activity.getString(R.string.log_error_unreadable) }
                throw Exception("HTTP $responseCode: $errorString")
            }
        }
    }

    private fun performGetRequest(urlString: String, token: String): String {
        val url = URL(urlString)
        val conn = url.openConnection() as HttpURLConnection
        conn.readTimeout = READ_TIMEOUT_MS
        tracked(conn) {
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", "Bearer $token")

            val responseCode = conn.responseCode
            if (responseCode == HttpURLConnection.HTTP_OK) {
                return BufferedReader(InputStreamReader(conn.inputStream)).readText()
            } else {
                 throw Exception("HTTP $responseCode")
            }
        }
    }

    companion object {
        private const val TAG = "TestsAndLogs"
        private const val PREFS_NAME = "tests_and_logs_prefs"
        private const val KEY_TEST_MODEL = "test_model_id"
        private const val STATE_MIC_CARD = "mic_card_shown"
        private const val STATE_MIC_REFUSED = "mic_refused"
        private const val STATE_AUDIO_MODEL = "audio_model"
        private const val STATE_AUDIO_EMBEDDING = "audio_embedding"
        private const val STATE_VISION_MODEL = "vision_model"
        /** How long a test waits for the server to answer: Android's default would end a slow first token (an audio prompt on a CPU) early; the server's own limit for a generation is 10 minutes. */
        private const val READ_TIMEOUT_MS = 600_000
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }
}
