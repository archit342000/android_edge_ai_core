package com.aanand.edgeaicore

import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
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
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.button.MaterialButton
import com.google.gson.Gson
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
 * The Tests and logs fold on the Server page: the six tests, trying a context size, the microphone card or notice and the
 * user-visible log. The tests call the app's own server over HTTP like any client. Applies only the [Controls] [render]
 * is handed; [MainActivity.render] decides them. Opening or shutting the fold is reported to [onFoldOpenChanged] (the tab
 * becomes a reading screen while it is open).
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
    private val btnProbeContext: MaterialButton = activity.findViewById(R.id.btn_probe_context)
    private val etProbeContext: EditText = activity.findViewById(R.id.et_probe_context)
    private val tvTestsReason: TextView = activity.findViewById(R.id.tv_tests_reason)
    private val tvProbeReason: TextView = activity.findViewById(R.id.tv_probe_reason)
    private val tvProbeSizeReason: TextView = activity.findViewById(R.id.tv_probe_size_reason)
    private val cardExplainMic: View = activity.findViewById(R.id.card_explain_mic)
    private val noticeMic: View = activity.findViewById(R.id.notice_mic)
    private val tvLogs: TextView = activity.findViewById(R.id.tv_logs)
    private val testButtons = mapOf(
        BusyTask.TEST_INFERENCE to btnTestInference, BusyTask.TEST_MULTI_TURN to btnTestMultiTurn,
        BusyTask.TEST_VISION to btnTestVision, BusyTask.TEST_AUDIO to btnTestAudio,
        BusyTask.TEST_HEALTH to btnTestHealth, BusyTask.TEST_LOAD to btnTestLoad,
        BusyTask.PROBE_CONTEXT to btnProbeContext,
    )
    private val labels = testButtons.values.associateWith { it.text }
    private val gson = Gson()

    /** The last probe result already written to the log, so a result that arrived while paused is logged once. */
    private var loggedProbe: ContextProbeResult? = null
    private var micCardShown = false
    private var micAwaiting = false
    /** The microphone was refused; the notice stays until it is allowed. */
    private var micRefused = false
    /** The last Try this size was pressed with a size that is not a whole number above 0; cleared by editing the box. */
    private var probeSizeInvalid = false
    private var audioFile: File? = null
    private var isRecording = false
    private var recordingJob: Job? = null

    /** Whether the fold is open (kept across recreation). */
    val isFoldOpen: Boolean get() = foldBody.isVisible

    init {
        foldHeader.setOnClickListener { setFoldOpen(!foldBody.isVisible, animate = true) }
    }

    /** Listens for the test and probe buttons. */
    fun restore() {
        btnTestInference.setOnClickListener {
            runTestInference()
        }

        btnTestVision.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            selectImageLauncher.launch(intent)
        }

        btnTestAudio.setOnClickListener {
            if (ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                startAudioRecording()
            } else {
                // Explain first; the system prompt comes only from the card's allow button.
                micCardShown = true
                host.render()
            }
        }

        btnTestMultiTurn.setOnClickListener { runTestMultiTurn() }

        btnTestHealth.setOnClickListener {
            val token = tokens.getOrGenerateToken()
            host.startBusy(BusyTask.TEST_HEALTH)
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val result = performGetRequest("${MainActivity.SERVER_ADDRESS}/v1/health", token)
                    withContext(Dispatchers.Main) {
                        // The answer holds the status only: the models ready are counted in the registry, which the server reads too.
                        val ready = ModelRegistry.getInstance(activity).snapshot().count { it.state == EntryState.READY }
                        val withModels = activity.resources.getQuantityText(R.plurals.log_health, ready).toString()
                        appendLog(HealthReading.logLine(result, ready, withModels, activity.getString(R.string.log_health_status)))
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        appendLog(activity.getString(R.string.log_health_failed, e.message))
                    }
                } finally {
                    host.endBusy(BusyTask.TEST_HEALTH)
                }
            }
        }

        btnTestLoad.setOnClickListener {
            val token = tokens.getOrGenerateToken()
            host.startBusy(BusyTask.TEST_LOAD)
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val result = performGetRequest("${MainActivity.SERVER_ADDRESS}/v1/load", token)
                    withContext(Dispatchers.Main) {
                        appendLog(LoadReading.logLine(
                            result, activity.getString(R.string.log_load), activity.getString(R.string.log_load_total),
                            activity.getString(R.string.log_load_unreadable)
                        ))
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        appendLog(activity.getString(R.string.log_load_failed, e.message))
                    }
                } finally {
                    host.endBusy(BusyTask.TEST_LOAD)
                }
            }
        }

        btnProbeContext.setOnClickListener { startProbe() }
        etProbeContext.doAfterTextChanged {
            if (probeSizeInvalid) {
                probeSizeInvalid = false
                host.render()
            }
        }
    }

    /** Keeps the microphone card and notice across recreation (a turn of the screen, day to night). */
    fun saveState(out: Bundle) {
        out.putBoolean(STATE_MIC_CARD, micCardShown)
        out.putBoolean(STATE_MIC_REFUSED, micRefused)
    }

    /** Brings back what [saveState] kept; call before the first render. */
    fun restoreState(saved: Bundle?) {
        if (saved == null) return
        micCardShown = saved.getBoolean(STATE_MIC_CARD)
        micRefused = saved.getBoolean(STATE_MIC_REFUSED)
    }

    /** The test buttons with their busy labels, the reason lines, a bad size and the microphone card or notice. */
    fun render(c: Controls) {
        for ((task, button) in testButtons) {
            val state = c.tests.getValue(task)
            button.isEnabled = state.enabled
            val busyLabel = when {
                task == BusyTask.TEST_AUDIO && isRecording -> R.string.busy_recording
                task == BusyTask.PROBE_CONTEXT -> R.string.busy_trying
                else -> R.string.busy_running
            }
            host.ui.setBusy(button, state.busy, labels.getValue(button), activity.getString(busyLabel))
        }
        host.showReason(tvTestsReason, c.testsReason)
        host.showReason(tvProbeReason, c.probeReason)
        etProbeContext.isActivated = probeSizeInvalid
        tvProbeSizeReason.visibility = if (probeSizeInvalid) View.VISIBLE else View.GONE
        renderMic()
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
    fun onImagePicked(uri: Uri) = runTestVision(uri)

    /** Android's answer to the microphone request; the caller redraws. A refusal leaves the notice in the card's place. */
    fun onMicrophoneAnswer(isGranted: Boolean) {
        micAwaiting = false
        micCardShown = false
        micRefused = !isGranted
        if (isGranted) {
            startAudioRecording()
        } else {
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
        host.ui.bindExplainCard(
            cardExplainMic, activity.getString(R.string.explain_microphone_title), activity.getString(R.string.explain_microphone_body),
            activity.getString(R.string.explain_microphone_allow), !micAwaiting,
            onAllow = {
                micAwaiting = true
                host.render()
                requestPermissionLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
            },
            onNotNow = {
                micCardShown = false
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
        } catch (e: Exception) {
            Log.e(TAG, "Could not start the context probe", e)
            ContextProbeStore.abandon(claim)
            host.ui.brief(activity.getString(R.string.probe_start_failed))
            host.render()
        }
    }

    private fun startAudioRecording() {
        if (isRecording) return
        isRecording = true
        // The audio test stays busy through the recording and the request; every exit below ends it.
        host.startBusy(BusyTask.TEST_AUDIO)
        appendLog(activity.getString(R.string.log_recording))

        try {
            val file = File(activity.cacheDir, "test_audio.wav")
            audioFile = file
            val bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)

            if (ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                appendLog(activity.getString(R.string.log_mic_missing))
                isRecording = false
                host.endBusy(BusyTask.TEST_AUDIO)
                return
            }

            val recorder = AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT, bufferSize)

            recordingJob = CoroutineScope(Dispatchers.IO).launch {
                try {
                    val data = ByteArray(bufferSize)
                    FileOutputStream(file).use { output ->
                        // Leave space for 44-byte WAV header
                        output.write(ByteArray(44))

                        recorder.startRecording()
                        val startTime = System.currentTimeMillis()

                        while (isRecording && System.currentTimeMillis() - startTime < 5000) {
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
                        stopAudioRecording()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Recording failed", e)
                    withContext(Dispatchers.Main) {
                        isRecording = false
                        appendLog(activity.getString(R.string.log_recording_failed, e.message))
                        host.endBusy(BusyTask.TEST_AUDIO)
                    }
                } finally {
                    recorder.release()
                }
            }

        } catch (e: Exception) {
            isRecording = false
            appendLog(activity.getString(R.string.log_recording_failed, e.message))
            host.endBusy(BusyTask.TEST_AUDIO)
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

    private fun stopAudioRecording() {
        isRecording = false
        appendLog(activity.getString(R.string.log_recording_done))
        runTestAudio()
    }

    private fun runTestAudio() {
        val file = audioFile ?: run {
            host.endBusy(BusyTask.TEST_AUDIO)
            return
        }
        val token = tokens.getOrGenerateToken()
        host.render()

        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_audio)))
        CoroutineScope(Dispatchers.IO).launch {
             try {
                // Step 3: Encode audio
                val bytes = file.readBytes()
                val base64Audio = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)

                val messages = listOf(
                    ChatMessage("user", gson.toJsonTree(listOf(
                        mapOf("type" to "text", "text" to activity.getString(R.string.test_prompt_audio)),
                        mapOf("type" to MessageParts.TYPE_AUDIO, MessageParts.TYPE_AUDIO to mapOf("data" to base64Audio, "format" to "wav"))
                    )))
                )

                val req = ChatCompletionRequest(model = "gemma-audio", messages = messages, stream = true)

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_assistant))
                }

                performStreamingChatRequest(req, token) { chunk ->
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_finished, activity.getString(R.string.test_audio)))
                }
             } catch (e: Exception) {
                 withContext(Dispatchers.Main) {
                     appendLog(activity.getString(R.string.log_test_failed, activity.getString(R.string.test_audio), e.message))
                 }
             } finally {
                 file.delete()
                 host.endBusy(BusyTask.TEST_AUDIO)
             }
        }
    }

    private fun runTestVision(imageUri: Uri) {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_VISION)
        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_vision)))

        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Encode image
                val base64Image = getBase64EncodedImage(imageUri)
                if (base64Image == null) {
                    withContext(Dispatchers.Main) {
                         appendLog(activity.getString(R.string.log_image_unreadable))
                    }
                    return@launch
                }

                val messages = listOf(
                    ChatMessage("user", gson.toJsonTree(listOf(
                        mapOf("type" to "text", "text" to activity.getString(R.string.test_prompt_image)),
                        mapOf("type" to "image_url", "image_url" to mapOf("url" to "data:image/jpeg;base64,$base64Image"))
                    )))
                )

                val req = ChatCompletionRequest(model = "gemma-vision", messages = messages, stream = true)

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_assistant))
                }

                performStreamingChatRequest(req, token) { chunk ->
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_finished, activity.getString(R.string.test_vision)))
                }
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
        } catch (e: Exception) {
            Log.e(TAG, "Error encoding image", e)
            null
        }
    }

    private fun runTestInference() {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_INFERENCE)
        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_inference)))

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prompt = activity.getString(R.string.test_prompt_hello)
                val messages = listOf(ChatMessage("user", JsonPrimitive(prompt)))
                // Enable streaming
                val req = ChatCompletionRequest(model = "gemma", messages = messages, stream = true)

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
            } catch (e: Exception) {
                 withContext(Dispatchers.Main) {
                     appendLog(activity.getString(R.string.log_test_failed, activity.getString(R.string.test_inference), e.message))
                 }
            } finally {
                host.endBusy(BusyTask.TEST_INFERENCE)
            }
        }
    }

    private fun runTestMultiTurn() {
        val token = tokens.getOrGenerateToken()
        host.startBusy(BusyTask.TEST_MULTI_TURN)
        appendLog(activity.getString(R.string.log_test_started, activity.getString(R.string.test_multiturn)))

        CoroutineScope(Dispatchers.IO).launch {
            try {
                // Turn 1
                val firstPrompt = activity.getString(R.string.test_prompt_first)
                val messages = mutableListOf(ChatMessage("user", JsonPrimitive(firstPrompt)))
                var req = ChatCompletionRequest(model = "gemma", messages = messages, stream = true)

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_user, firstPrompt))
                    appendLog(activity.getString(R.string.log_assistant))
                }

                var reply1 = ""
                performStreamingChatRequest(req, token) { chunk ->
                    reply1 += chunk
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }
                messages.add(ChatMessage("assistant", JsonPrimitive(reply1)))

                // Turn 2
                delay(1000)
                // Ask about the first message explicitly: "What did I just ask?" is read by
                // small models (Gemma 4 E2B) as the current question.
                val turn2Prompt = activity.getString(R.string.test_prompt_second)
                messages.add(ChatMessage("user", JsonPrimitive(turn2Prompt)))
                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_user, turn2Prompt))
                    appendLog(activity.getString(R.string.log_assistant))
                }

                req = ChatCompletionRequest(model = "gemma", messages = messages, stream = true)
                var reply2 = ""
                performStreamingChatRequest(req, token) { chunk ->
                    reply2 += chunk
                    activity.runOnUiThread { appendLog(chunk, newLine = false) }
                }

                withContext(Dispatchers.Main) {
                    appendLog(activity.getString(R.string.log_test_finished, activity.getString(R.string.test_multiturn)))
                }

            } catch (e: Exception) {
                withContext(Dispatchers.Main) { appendLog(activity.getString(R.string.log_test_failed, activity.getString(R.string.test_multiturn), e.message)) }
            } finally {
                host.endBusy(BusyTask.TEST_MULTI_TURN)
            }
        }
    }

    private fun performChatRequest(req: ChatCompletionRequest, token: String): ChatCompletionResponse {
        val url = URL("${MainActivity.SERVER_ADDRESS}/v1/chat/completions")
        val conn = url.openConnection() as HttpURLConnection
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

    private fun performStreamingChatRequest(req: ChatCompletionRequest, token: String, onChunk: (String) -> Unit) {
        val url = URL("${MainActivity.SERVER_ADDRESS}/v1/chat/completions")
        val conn = url.openConnection() as HttpURLConnection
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

    private fun performGetRequest(urlString: String, token: String): String {
        val url = URL(urlString)
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.setRequestProperty("Authorization", "Bearer $token")

        val responseCode = conn.responseCode
        if (responseCode == HttpURLConnection.HTTP_OK) {
            return BufferedReader(InputStreamReader(conn.inputStream)).readText()
        } else {
             throw Exception("HTTP $responseCode")
        }
    }

    companion object {
        private const val TAG = "TestsAndLogs"
        private const val STATE_MIC_CARD = "mic_card_shown"
        private const val STATE_MIC_REFUSED = "mic_refused"
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
    }
}
