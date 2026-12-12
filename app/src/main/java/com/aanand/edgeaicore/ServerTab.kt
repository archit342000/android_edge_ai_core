package com.aanand.edgeaicore

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.view.marginTop
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import dev.architanand.console.views.R as ConsoleR

/**
 * The Server page: the status line, the model, the Run server and network switches, the error notice, the context of the
 * running model and the notification and battery explain cards. Starts and stops the service. Applies only the
 * [Controls] [render] is handed; [MainActivity.render] decides them.
 */
class ServerTab(
    private val host: TabHost,
    private val backend: BackendTab,
    private val selectModelLauncher: ActivityResultLauncher<Intent>,
    private val notificationPermissionLauncher: ActivityResultLauncher<String>,
    private val batteryExemptionLauncher: ActivityResultLauncher<Intent>,
) {
    private val activity = host.activity
    private val btnSelectModel: MaterialButton = activity.findViewById(R.id.btn_select_model)
    private val tvModelPath: TextView = activity.findViewById(R.id.tv_model_path)
    private val switchEnableServer: MaterialSwitch = activity.findViewById(R.id.switch_enable_server)
    private val switchAllowNetwork: MaterialSwitch = activity.findViewById(R.id.switch_allow_network)
    private val tvStatus: TextView = activity.findViewById(R.id.tv_status)
    private val ivStatusLight: ImageView = activity.findViewById(R.id.iv_status_light)
    private val tvStatusWord: TextView = activity.findViewById(R.id.tv_status_word)
    private val workingDots: ViewGroup = activity.findViewById(R.id.working_dots)
    private val tvStatusAside: TextView = activity.findViewById(R.id.tv_status_aside)
    private val openBlock: View = activity.findViewById(R.id.open_block)
    private val serverPanel: View = activity.findViewById(R.id.server_panel)
    private val foldBox: View = activity.findViewById(R.id.fold_diagnostics_box)
    private val readingHidden: List<View> = listOf(
        activity.findViewById(R.id.tv_headline), activity.findViewById(R.id.tv_server_address), activity.findViewById(R.id.server_controls),
    )
    private val openSpacing = Spacing(openBlock.paddingTop, openBlock.paddingBottom, serverPanel.paddingTop, foldBox.marginTop)
    private val tvSwitchReason: TextView = activity.findViewById(R.id.tv_switch_reason)
    private val tvModelContext: TextView = activity.findViewById(R.id.tv_model_context)
    private val progressModelCopy: LinearProgressIndicator = activity.findViewById(R.id.progress_model_copy)
    private val noticeError: View = activity.findViewById(R.id.notice_error)
    private val cardExplain: View = activity.findViewById(R.id.card_explain)
    private val labels = mapOf(btnSelectModel to btnSelectModel.text)
    private var selectedModelPath: String? = null
    private var awaitingCard: ExplainCard? = null

    /** What the person asked the service for that it has not answered yet; read by [MainActivity.render]. */
    var pendingAction = PendingAction.NONE
        private set

    /** True while Tests and logs is open: the tab is a reading screen, its top block only the status line. */
    private var reading = false

    /** Whether a model file is selected. */
    val hasModel: Boolean get() = selectedModelPath != null

    init {
        activity.findViewById<TextView>(R.id.tv_server_address).text = MainActivity.SERVER_ADDRESS
    }

    /**
     * At 1024 and over the content header carries the status, so the Server page does not show its light and word again.
     * The working dots stay: the header has none of its own.
     */
    fun leaveStatusToHeader() {
        listOf(ivStatusLight, tvStatusWord).forEach { it.visibility = View.GONE }
        // With the light and word gone the dots start the line, so they drop the gap that followed the word.
        workingDots.updateLayoutParams<ViewGroup.MarginLayoutParams> { marginStart = 0 }
    }

    /**
     * Tests and logs opened or shut: open, the tab is a reading screen (edge.mjs tests()): the status line with what the server runs
     * on at its end, the error notice if there is one, then the fold; the headline, the address and the tab's own controls go.
     */
    fun setReading(open: Boolean) {
        reading = open
        readingHidden.forEach { it.visibility = if (open) View.GONE else View.VISIBLE }
        tvStatusAside.visibility = if (open) View.VISIBLE else View.GONE
        val r = activity.resources
        val spacing = if (open) Spacing(
            r.getDimensionPixelSize(ConsoleR.dimen.console_space_16), 0, r.getDimensionPixelSize(ConsoleR.dimen.console_space_12), 0,
        ) else openSpacing
        openBlock.updatePadding(top = spacing.blockTop, bottom = spacing.blockBottom)
        serverPanel.updatePadding(top = spacing.panelTop)
        foldBox.updateLayoutParams<ViewGroup.MarginLayoutParams> { topMargin = spacing.foldTop }
    }

    /** Shows the saved model (logging it) and the network setting, then listens for the controls. */
    fun restore() {
        val prefs = activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        val savedPath = prefs.getString(KEY_MODEL_PATH, null)
        if (savedPath != null) {
            val file = File(savedPath)
            if (file.exists()) {
                selectedModelPath = savedPath
                tvModelPath.text = savedPath
                host.appendLog(activity.getString(R.string.log_model_restored, savedPath))
            }
        }

        btnSelectModel.setOnClickListener { openModelPicker() }

        // A click, not a checked-change listener: the switch shows what the person chose until render() shows the state.
        switchEnableServer.setOnClickListener {
            if (switchEnableServer.isChecked) requestStart() else requestStop()
        }

        // An ordinary setting: stored at once; a running listener (any status but off) is rebound by the service.
        switchAllowNetwork.isChecked = NetworkSetting.get(activity)
        switchAllowNetwork.setOnClickListener { applyNetworkSetting(switchAllowNetwork.isChecked) }
    }

    /** The service answered (or the activity came back): nothing is pending any more. */
    fun clearPendingAction() {
        pendingAction = PendingAction.NONE
    }

    /**
     * The page's status light and [word], the status detail, the working dots, the Run server switch, the model button
     * and copy progress, the error notice, the running model's context and the explain card.
     */
    fun render(c: Controls, status: ServerStatusSnapshot, word: String) {
        ivStatusLight.setImageLevel(c.kind.ordinal)
        host.ui.setLightPulsing(ivStatusLight, c.working)
        tvStatusWord.text = word
        // An error's detail is in the notice strip, so it is not repeated above it.
        tvStatus.text = if (c.kind == status.kind && c.kind != ServerStatus.ERROR) status.detail else ""
        tvStatus.visibility = if (tvStatus.text.isEmpty() || reading) View.GONE else View.VISIBLE
        // On the reading screen the detail moves to the end of the status line, or says which size is being tried.
        val trying = ContextProbeStore.running
        tvStatusAside.text = if (trying != null) activity.resources.getQuantityString(R.plurals.status_trying_size, trying, trying) else tvStatus.text
        host.ui.setDotsWorking(workingDots, c.working && !reading)

        switchEnableServer.isChecked = c.switchChecked
        switchEnableServer.isEnabled = c.switchEnabled
        host.showReason(tvSwitchReason, c.switchReason)
        btnSelectModel.isEnabled = c.selectModel.enabled
        host.ui.setBusy(btnSelectModel, c.selectModel.busy, labels.getValue(btnSelectModel), activity.getString(R.string.busy_copying))
        progressModelCopy.visibility = if (c.selectModel.busy) View.VISIBLE else View.GONE

        renderErrorNotice(c, status)

        renderContext(status)
        renderExplainCards(status.kind)
    }

    /** The error strip: a bad notice with the status detail and its one action, Try again or Select model. */
    private fun renderErrorNotice(c: Controls, status: ServerStatusSnapshot) {
        val action = c.errorAction ?: return host.ui.hideNotice(noticeError)
        host.ui.showNotice(
            noticeError, status.detail, NoticeKind.BAD,
            activity.getString(if (action == ErrorAction.SELECT_MODEL) R.string.select_model else R.string.try_again),
            c.errorActionEnabled,
        ) {
            when (action) {
                ErrorAction.TRY_AGAIN -> requestStart()
                ErrorAction.SELECT_MODEL -> openModelPicker()
            }
        }
    }

    /** The model file the person picked: copied into the app's files. */
    fun onModelPicked(uri: Uri) = copyModelFile(uri)

    /** Records an answer to an explain card ("Not now", the system's answer, or a failed launch); it is not shown again. */
    fun answerCard(card: ExplainCard) {
        activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).edit {
            putBoolean(if (card == ExplainCard.NOTIFICATIONS) KEY_ANSWERED_NOTIFICATIONS else KEY_ANSWERED_BATTERY, true)
        }
        if (awaitingCard == card) awaitingCard = null
        host.render()
    }

    /** Maps the running model's context state (decided in [ContextPanel]) to the Server lines. */
    private fun renderContext(status: ServerStatusSnapshot) {
        val server = ContextPanel.server(status)
        tvModelContext.visibility = if (server == null) View.GONE else View.VISIBLE
        if (server != null) {
            val model = when {
                server.declared == null -> activity.getString(R.string.context_server_model_undeclared, server.modelId)
                server.dynamic -> activity.getString(R.string.context_server_model_dynamic, server.modelId, server.declared)
                else -> activity.getString(R.string.context_server_model, server.modelId, server.declared)
            }
            val size = when (server.tokens) {
                null -> activity.getString(R.string.context_server_size_default)
                else -> activity.getString(R.string.context_server_size, server.tokens)
            }
            tvModelContext.text = activity.getString(R.string.context_server_lines, model, size)
        }
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return answerCard(ExplainCard.NOTIFICATIONS)
        awaitingCard = ExplainCard.NOTIFICATIONS
        host.render()
        notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    // The exemption keeps the foreground service alive (docs/standards/android.md); it is asked for only from its card.
    @android.annotation.SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        awaitingCard = ExplainCard.BATTERY
        host.render()
        try {
            batteryExemptionLauncher.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${activity.packageName}".toUri()))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No screen for the battery exemption", e)
            answerCard(ExplainCard.BATTERY)
        }
    }

    private fun renderExplainCards(kind: ServerStatus) {
        val prefs = activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        val notificationsMissing = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(activity, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        val batteryMissing = !(activity.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(activity.packageName)
        val choice = ExplainCardPolicy.next(
            ExplainCardState(
                kind, notificationsMissing, batteryMissing,
                prefs.getBoolean(KEY_ANSWERED_NOTIFICATIONS, false), prefs.getBoolean(KEY_ANSWERED_BATTERY, false), awaitingCard,
            )
        )
        when (choice.card) {
            null -> cardExplain.visibility = View.GONE
            ExplainCard.NOTIFICATIONS -> host.ui.bindExplainCard(
                cardExplain, activity.getString(R.string.explain_notifications_title), activity.getString(R.string.explain_notifications_body),
                activity.getString(R.string.explain_notifications_allow), choice.buttonsEnabled,
                onAllow = { askNotifications() }, onNotNow = { answerCard(ExplainCard.NOTIFICATIONS) },
            )
            ExplainCard.BATTERY -> host.ui.bindExplainCard(
                cardExplain, activity.getString(R.string.explain_battery_title), activity.getString(R.string.explain_battery_body),
                activity.getString(R.string.explain_battery_allow), choice.buttonsEnabled,
                onAllow = { askBatteryExemption() }, onNotNow = { answerCard(ExplainCard.BATTERY) },
            )
        }
    }

    private fun openModelPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        selectModelLauncher.launch(intent)
    }

    /** Switching the server on (or "Try again"): checks the context size, then asks the service to start. */
    private fun requestStart() {
        val contextTokens = backend.contextSizeForStart()
        if (contextTokens == null) {
            host.ui.brief(activity.getString(R.string.context_size_check_backend))
            host.render()
            return
        }
        pendingAction = PendingAction.START
        try {
            startInferenceService(contextTokens)
            host.appendLog(activity.getString(R.string.log_starting))
            host.ripple()
        } catch (e: IllegalStateException) {
            couldNotReachService(e)
        } catch (e: SecurityException) {
            couldNotReachService(e)
        }
        host.render()
    }

    private fun applyNetworkSetting(allow: Boolean) {
        NetworkSetting.set(activity, allow)
        if (ServerStatusStore.current.kind == ServerStatus.OFF) return
        try {
            activity.startService(Intent(activity, InferenceService::class.java).apply { action = InferenceService.ACTION_SET_NETWORK })
            host.ui.brief(activity.getString(R.string.network_restarting))
        } catch (e: IllegalStateException) {
            revertNetworkSetting(allow, e)
        } catch (e: SecurityException) {
            revertNetworkSetting(allow, e)
        }
    }

    /** The service could not be told: keep the stored value and the switch in line with the listener that is still up. */
    private fun revertNetworkSetting(attempted: Boolean, e: Exception) {
        NetworkSetting.set(activity, !attempted)
        switchAllowNetwork.isChecked = !attempted
        couldNotReachService(e)
    }

    private fun requestStop() {
        pendingAction = PendingAction.STOP
        try {
            stopInferenceService()
            host.appendLog(activity.getString(R.string.log_stopping))
        } catch (e: IllegalStateException) {
            couldNotReachService(e)
        } catch (e: SecurityException) {
            couldNotReachService(e)
        }
        host.render()
    }

    private fun couldNotReachService(e: Exception) {
        pendingAction = PendingAction.NONE
        Log.e(TAG, "Could not reach the inference service", e)
        host.ui.brief(activity.getString(R.string.service_unreachable))
    }

    /** Starts the service with the settings on screen; [contextTokens] is the checked context size (0 = model default). */
    private fun startInferenceService(contextTokens: Int) {
        val intent = Intent(activity, InferenceService::class.java).apply {
            putExtra(InferenceService.EXTRA_MODEL_PATH, selectedModelPath)
        }
        backend.fillStartIntent(intent, contextTokens)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            activity.startForegroundService(intent)
        } else {
            activity.startService(intent)
        }
    }

    private fun stopInferenceService() {
        val intent = Intent(activity, InferenceService::class.java).apply {
            action = InferenceService.ACTION_STOP
        }
        activity.startService(intent)
    }

    private fun copyModelFile(uri: Uri) {
        host.appendLog(activity.getString(R.string.log_copying_model))
        // A known size gives a progress bar with an amount; otherwise it moves without one. Set while it is hidden.
        progressModelCopy.isIndeterminate = true
        host.startBusy(BusyTask.MODEL_COPY)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val size = getFileSize(uri)
                if (size > 0) {
                    withContext(Dispatchers.Main) {
                        progressModelCopy.max = PROGRESS_MAX
                        progressModelCopy.setProgressCompat(0, false)
                    }
                }
                val fileName = getFileName(uri) ?: "model.litertlm"
                // Ensure it ends with a valid extension, or append .litertlm as default
                val validFileName = if (fileName.endsWith(".litertlm") || fileName.endsWith(".bin") || fileName.endsWith(".tflite")) {
                    fileName
                } else {
                    "$fileName.litertlm"
                }

                val destinationFile = File(activity.filesDir, validFileName)

                activity.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destinationFile).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        var copied = 0L
                        var lastPost = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            copied += read
                            val now = System.currentTimeMillis()
                            if (size > 0 && now - lastPost >= PROGRESS_INTERVAL_MS) {
                                lastPost = now
                                val progress = (copied * PROGRESS_MAX / size).toInt()
                                activity.runOnUiThread { progressModelCopy.setProgressCompat(progress, true) }
                            }
                        }
                    }
                }

                selectedModelPath = destinationFile.absolutePath

                // Save path
                activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(KEY_MODEL_PATH, selectedModelPath)
                    .apply()

                withContext(Dispatchers.Main) {
                    tvModelPath.text = selectedModelPath
                    host.appendLog(activity.getString(R.string.log_model_copied, selectedModelPath))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error copying file", e)
                withContext(Dispatchers.Main) {
                    host.appendLog(activity.getString(R.string.log_copy_failed, e.message))
                }
            } finally {
                host.endBusy(BusyTask.MODEL_COPY)
            }
        }
    }

    /** The picked file's size in bytes, or -1 when the provider does not say. */
    private fun getFileSize(uri: Uri): Long {
        if (uri.scheme != "content") return -1
        activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                val index = it.getColumnIndex(OpenableColumns.SIZE)
                if (index != -1 && !it.isNull(index)) return it.getLong(index)
            }
        }
        return -1
    }

    private fun getFileName(uri: Uri): String? {
        var result: String? = null
        if (uri.scheme == "content") {
            val cursor = activity.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index != -1) {
                        result = it.getString(index)
                    }
                }
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/')
            if (cut != null && cut != -1) {
                result = result?.substring(cut + 1)
            }
        }
        return result
    }

    /** The top block's and the panel's spacing above the fold, on the open screen or the reading screen. */
    private data class Spacing(val blockTop: Int, val blockBottom: Int, val panelTop: Int, val foldTop: Int)

    companion object {
        private const val TAG = "ServerTab"
        private const val COPY_BUFFER_BYTES = 1 shl 16
        private const val PROGRESS_MAX = 1000
        private const val PROGRESS_INTERVAL_MS = 250L
        private const val KEY_MODEL_PATH = "model_path"
        private const val KEY_ANSWERED_NOTIFICATIONS = "explain_notifications_answered"
        private const val KEY_ANSWERED_BATTERY = "explain_battery_answered"
    }
}
