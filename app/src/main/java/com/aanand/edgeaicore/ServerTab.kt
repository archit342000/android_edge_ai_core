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
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import dev.architanand.console.views.R as ConsoleR

/**
 * The Server page: the state as the headline with its lines, the box of the models kept loaded, the Run server and network switches,
 * the notice and the notification and battery explain cards. Starts and stops the service. Applies only the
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
    private val registry = ModelRegistry.getInstance(activity)
    private val switchEnableServer: MaterialSwitch = activity.findViewById(R.id.switch_enable_server)
    private val switchAllowNetwork: MaterialSwitch = activity.findViewById(R.id.switch_allow_network)
    private val tvStatus: TextView = activity.findViewById(R.id.tv_status)
    private val ivStatusLight: ImageView = activity.findViewById(R.id.iv_status_light)
    private val tvStatusWord: TextView = activity.findViewById(R.id.tv_status_word)
    private val workingDots: ViewGroup = activity.findViewById(R.id.working_dots)
    private val tvStatusAside: TextView = activity.findViewById(R.id.tv_status_aside)
    private val openBlock: View = activity.findViewById(R.id.open_block)
    private val serverColumn: View = activity.findViewById(R.id.server_column)
    private val statusLine: View = activity.findViewById(R.id.status_line)
    private val serverPanel: View = activity.findViewById(R.id.server_panel)
    private val foldBox: View = activity.findViewById(R.id.fold_diagnostics_box)
    private val readingHidden: List<View> = listOf(
        activity.findViewById(R.id.tv_headline), activity.findViewById(R.id.tv_server_address), activity.findViewById(R.id.server_controls),
    )
    private val openSpacing = Spacing(openBlock.paddingTop, openBlock.paddingBottom, serverPanel.paddingTop, foldBox.marginTop)
    private val tvSwitchReason: TextView = activity.findViewById(R.id.tv_switch_reason)
    private val tvHeadline: TextView = activity.findViewById(R.id.tv_headline)
    private val tvServerAddress: TextView = activity.findViewById(R.id.tv_server_address)
    private val tvNetworkAddress: TextView = activity.findViewById(R.id.tv_network_address)
    private val btnSelectModelMain: MaterialButton = activity.findViewById(R.id.btn_select_model_main)
    private val boxModel: ViewGroup = activity.findViewById(R.id.box_model)
    private val noticeError: View = activity.findViewById(R.id.notice_error)
    private val cardExplain: View = activity.findViewById(R.id.card_explain)
    private var awaitingCard: ExplainCard? = null
    private var networkAddress: String? = null
    private var addressJob: Job? = null
    private var replacedAfter: ServerStatusSnapshot? = null
    /** The text of the rows now in the model box; the box is built again only when it changes. */
    private var shownRows: List<List<String>> = emptyList()

    /** What the person asked the service for that it has not answered yet; read by [MainActivity.render]. */
    var pendingAction = PendingAction.NONE
        private set

    /** True while Tests and logs is open: the tab is a reading screen, its top block only the status line. */
    private var reading = false

    /** The models kept loaded with their states: the registry's while the server is off, the service's status otherwise. */
    fun models(status: ServerStatusSnapshot): List<ModelLine> =
        ServerLines.kept(status, registry.snapshot().map { ModelLine.of(it) })

    /** Whether a file was picked since the status now shown (a failure it may fix): its action is Try again, not Select model. */
    val replacedSinceFailure: Boolean get() = replacedAfter != null && replacedAfter === ServerStatusStore.current

    init {
        tvServerAddress.text = MainActivity.SERVER_ADDRESS
        // The top block stands bare on the open sphere (rule book 3.3): its dots give way to each line and to the light.
        DotSphereView.markBare(DotSphereView.Bare.WORDS, tvStatusWord, tvHeadline, tvStatus, tvServerAddress, tvNetworkAddress)
        DotSphereView.markBare(DotSphereView.Bare.SHAPE, ivStatusLight, workingDots)
    }

    /**
     * Tests and logs opened or shut: open, the tab is a reading screen (edge.mjs tests()): the status line with what the server runs
     * on at its end, the error notice if there is one, then the fold; the headline, the address and the tab's own controls go.
     */
    fun setReading(open: Boolean) {
        reading = open
        readingHidden.forEach { it.visibility = if (open) View.GONE else View.VISIBLE }
        tvStatusAside.visibility = if (open) View.VISIBLE else View.GONE
        // The open screen centres the whole hero, the light and its label included; the reading screen is a status line from edge to edge
        // on the reading panel (the page's panel, as Backend and Tokens have), so the sphere is behind glass.
        statusLine.updateLayoutParams<ViewGroup.LayoutParams> { width = if (open) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT }
        serverColumn.setBackgroundResource(if (open) R.drawable.page_panel else 0)
        serverColumn.elevation = activity.resources.getDimension(if (open) R.dimen.page_panel_elevation else R.dimen.elevation_none)
        val r = activity.resources
        val spacing = if (open) Spacing(
            r.getDimensionPixelSize(ConsoleR.dimen.console_space_16), 0, r.getDimensionPixelSize(ConsoleR.dimen.console_space_12), 0,
        ) else openSpacing
        openBlock.updatePadding(top = spacing.blockTop, bottom = spacing.blockBottom)
        serverPanel.updatePadding(top = spacing.panelTop)
        foldBox.updateLayoutParams<ViewGroup.MarginLayoutParams> { topMargin = spacing.foldTop }
    }

    /** Adopts the model 3.0.0 saved (if it is not in the registry yet), then listens for the controls. */
    fun restore() {
        val prefs = activity.getSharedPreferences(MainActivity.PREFS_NAME, MODE_PRIVATE)
        val savedPath = prefs.getString(KEY_MODEL_PATH, null)
        if (savedPath != null) {
            prefs.edit { remove(KEY_MODEL_PATH) }
            val file = File(savedPath)
            if (file.exists() && registry.get(LoadedModel.idFromPath(savedPath)) == null) {
                host.appendLog(activity.getString(R.string.log_model_restored, file.name))
                activity.lifecycleScope.launch {
                    try {
                        addToRegistry(file, announce = false)
                    } catch (e: Exception) {
                        Log.e(TAG, "The saved model could not be added to the list", e)
                    }
                }
            }
        }

        btnSelectModelMain.setOnClickListener { openModelPicker() }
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
     * The page's status light, the headline ([word], the state), the lines under it, the working dots, the switches and their
     * second lines, the model box (row, copy figures, facts, Backend row), the notice and the explain card.
     */
    fun render(c: Controls, status: ServerStatusSnapshot, word: String) {
        val kept = models(status)
        ivStatusLight.setImageLevel(c.kind.ordinal)
        host.ui.setLightPulsing(ivStatusLight, c.working)
        tvHeadline.text = word
        // The light's label is the app's name on the open screen; on the reading screen (Tests and logs open) it is the state, as the
        // headline is gone (edge.mjs tests()).
        tvStatusWord.text = if (reading) word else activity.getString(R.string.app_name)
        val hero = heroText(c.hero, status, kept)
        tvStatus.text = hero
        tvStatus.visibility = if (hero.isEmpty() || reading) View.GONE else View.VISIBLE
        // On the reading screen the end of the status line says what the server runs on, or which size is being tried.
        val trying = ContextProbeStore.running
        tvStatusAside.text = when {
            trying != null -> activity.resources.getQuantityString(R.plurals.status_trying_size, trying, trying)
            c.hero == HeroLine.MODELS -> hero
            else -> ""
        }
        val network = networkAddress
        tvNetworkAddress.visibility = if (network != null && NetworkSetting.get(activity) && !reading) View.VISIBLE else View.GONE
        if (network != null) tvNetworkAddress.text = activity.getString(R.string.network_address, network, MainActivity.SERVER_PORT)
        host.ui.setDotsWorking(workingDots, c.working)

        switchEnableServer.isChecked = c.switchChecked
        switchEnableServer.isEnabled = c.switchEnabled
        tvSwitchReason.text = activity.getString(runLineRes(c.run))
        switchAllowNetwork.isEnabled = c.networkEnabled

        btnSelectModelMain.visibility = if (c.selectModelAsMain && !reading) View.VISIBLE else View.GONE
        btnSelectModelMain.isEnabled = c.selectModel.enabled
        renderModelBox(models(status), c.kind)

        renderNotice(c, status)

        renderExplainCards(status.kind)
    }

    private fun heroText(line: HeroLine, status: ServerStatusSnapshot, models: List<ModelLine>): String = when (line) {
        HeroLine.NONE -> ""
        HeroLine.MODELS -> countText(models)
        HeroLine.START_TO_USE -> activity.getString(R.string.hero_start_to_use)
        HeroLine.NO_MODEL -> activity.getString(R.string.status_no_model)
        HeroLine.COPYING -> activity.getString(R.string.log_copying_model)
        HeroLine.STEP -> status.detail
        HeroLine.NONE_LOADED -> activity.getString(R.string.hero_none_loaded)
        HeroLine.PORT_MODELS_KEPT -> activity.getString(R.string.server_port_model_kept)
    }

    /** "2 models ready", "1 model ready, 1 loading" or "1 of 2 models ready" (hand-off screens server, server-loading, server-partfail). */
    private fun countText(models: List<ModelLine>): String {
        val count = ServerLines.count(models) ?: return ""
        val ready = activity.resources.getQuantityString(R.plurals.models_ready, count.ready, count.ready)
        return when (count.line) {
            CountLine.ALL_READY -> ready
            CountLine.SOME_LOADING -> activity.getString(R.string.models_ready_loading, ready, count.loading)
            CountLine.SOME_FAILED -> activity.getString(R.string.models_of_ready, count.ready, count.total)
        }
    }

    private fun runLineRes(line: RunLine) = when (line) {
        RunLine.SELECT_MODEL_FIRST -> R.string.reason_select_model_first
        RunLine.WAIT_FOR_COPY -> R.string.reason_wait_for_copy
        RunLine.STARTING -> R.string.run_starting
        RunLine.RESTARTING -> R.string.run_restarting
        RunLine.PHONE_ONLY -> R.string.run_phone_only
        RunLine.PHONE_AND_NETWORK -> R.string.run_phone_and_network
    }

    /** One row per model kept loaded (edge.mjs mrow): kind icon, id, "kind · size · state"; a press opens the Backend tab until the model's page exists. */
    private fun renderModelBox(models: List<ModelLine>, shown: ServerStatus) {
        boxModel.visibility = if (models.isEmpty()) View.GONE else View.VISIBLE
        val rows = models.map { line ->
            val kind = activity.getString(if (line.kind == EntryKind.CHAT) R.string.kind_chat else R.string.kind_embedding)
            listOf(line.id, line.kind.name, activity.getString(R.string.model_row_second, kind, ModelCopyFigures.size(line.sizeBytes), rowStateText(line, shown)))
        }
        if (rows == shownRows) return
        shownRows = rows
        boxModel.removeAllViews()
        val inflater = android.view.LayoutInflater.from(activity)
        for (r in rows) {
            val row = inflater.inflate(R.layout.row_server_model, boxModel, false)
            row.findViewById<ImageView>(R.id.iv_model_kind).setImageResource(if (r[1] == EntryKind.CHAT.name) R.drawable.ic_kind_chat else R.drawable.ic_kind_embedding)
            row.findViewById<TextView>(R.id.tv_model_id).text = r[0]
            row.findViewById<TextView>(R.id.tv_model_state).text = r[2]
            row.setOnClickListener { host.openBackend() }
            boxModel.addView(row)
        }
    }

    /** The notice words for [words] ([id] is the one failed model's id); empty when the service's own line stays. */
    private fun failureText(words: FailureWords?, id: String): String = when (words) {
        null -> ""
        FailureWords.ONE_MEMORY -> activity.getString(R.string.partfail_memory, id)
        FailureWords.ONE_OTHER -> activity.getString(R.string.partfail_other, id)
        FailureWords.SOME_MEMORY -> activity.getString(R.string.partfail_some_memory)
        FailureWords.SOME_OTHER -> activity.getString(R.string.partfail_some_other)
        FailureWords.SOME_DIFFER -> activity.getString(R.string.partfail_some_differ)
        FailureWords.NONE_MEMORY -> activity.getString(R.string.failed_all_memory)
        FailureWords.NONE_OTHER -> activity.getString(R.string.failed_all_other)
        FailureWords.NONE_DIFFER -> activity.getString(R.string.failed_all_differ)
    }

    private fun rowStateText(line: ModelLine, shown: ServerStatus): String = when (ServerLines.rowState(line, shown)) {
        RowState.READY_ON -> activity.getString(R.string.row_ready_on, line.backend)
        RowState.LOADING_ON -> activity.getString(R.string.row_loading_on, line.backend)
        RowState.WAITING -> activity.getString(R.string.row_waiting)
        RowState.LOADS_ON_START -> activity.getString(R.string.row_loads_on_start)
        RowState.NOT_LOADED -> activity.getString(R.string.row_not_loaded)
        RowState.NOT_ENOUGH_MEMORY -> activity.getString(R.string.row_not_enough_memory)
        RowState.FAILED_ON -> activity.getString(R.string.row_failed_on, line.backend)
    }

    /**
     * The strip: amber with the status detail while a rejected file left the old model running; amber with Try again while the server is
     * Ready and kept models failed (one, or several: shared reason or the rows); otherwise a bad notice with the status detail and its one action, Try again or Add model.
     */
    private fun renderNotice(c: Controls, status: ServerStatusSnapshot) {
        if (c.keptNotice) {
            host.ui.showNotice(noticeError, status.detail, NoticeKind.WARN)
            return
        }
        c.failedModel?.let { failed ->
            val words = failureText(ServerLines.failureWords(c.kind, status.reason, models(status)), failed.id)
            host.ui.showNotice(noticeError, words, NoticeKind.WARN, activity.getString(R.string.try_again), c.errorActionEnabled) { requestStart(retryOnly = true) }
            return
        }
        // Several models, none loaded: the notice names the shared reason, or points to the rows.
        val several = failureText(ServerLines.failureWords(c.kind, status.reason, models(status)), "")
        val detail = several.ifEmpty { status.detail }
        val action = c.errorAction ?: return host.ui.hideNotice(noticeError)
        host.ui.showNotice(
            noticeError, detail, NoticeKind.BAD,
            activity.getString(if (action == ErrorAction.SELECT_MODEL) R.string.add_model else R.string.try_again),
            c.errorActionEnabled,
        ) {
            when (action) {
                ErrorAction.TRY_AGAIN -> requestStart()
                ErrorAction.SELECT_MODEL -> openModelPicker()
            }
        }
    }

    /**
     * Reads the phone's address on the network off the main thread and shows it (while Allow other devices is on). A new read
     * replaces one still running; [stopReadingAddress] ends it.
     */
    fun refreshNetworkAddress() {
        addressJob?.cancel()
        addressJob = activity.lifecycleScope.launch {
            networkAddress = withContext(Dispatchers.IO) { NetworkAddress.read() }
            host.render()
        }
    }

    /** Ends a running address read (the screen is leaving). */
    fun stopReadingAddress() {
        addressJob?.cancel()
        addressJob = null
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
    private fun requestStart(retryOnly: Boolean = false) {
        val contextTokens = backend.contextSizeForStart()
        if (contextTokens == null) {
            host.ui.brief(activity.getString(R.string.context_size_check_backend))
            host.render()
            return
        }
        pendingAction = PendingAction.START
        try {
            startInferenceService(contextTokens, retryOnly)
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
        refreshNetworkAddress()
        // With no listener up (stopped, stopping, still loading or down after a failure) the setting is only saved.
        val status = ServerStatusStore.current
        if (ServerLines.networkSavesOnly(status.kind, status.reason, pendingAction)) return host.render()
        try {
            // The service shows the restart as its status (Starting, then Ready), so no brief message is needed.
            activity.startService(Intent(activity, InferenceService::class.java).apply { action = InferenceService.ACTION_SET_NETWORK })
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
    private fun startInferenceService(contextTokens: Int, retryOnly: Boolean) {
        // The first chat model kept loaded takes the Backend tab's settings; every other kept model loads beside it as its entry says.
        // Try again after a failed model only loads what is not loaded: the serving model is never reloaded.
        val chat = registry.keepLoaded().firstOrNull { it.kind == EntryKind.CHAT }.takeUnless { retryOnly }
        val intent = Intent(activity, InferenceService::class.java).apply {
            if (chat != null) {
                putExtra(InferenceService.EXTRA_MODEL_PATH, chat.path)
                putExtra(InferenceService.EXTRA_KEEP_OTHER_MODELS, true)
            } else {
                action = InferenceService.ACTION_START_SERVER
            }
        }
        if (chat != null) backend.fillStartIntent(intent, contextTokens)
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
        host.startBusy(BusyTask.MODEL_COPY)

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val fileName = getFileName(uri) ?: "model.litertlm"
                // Ensure it ends with a valid extension, or append .litertlm as default
                val validFileName = if (fileName.endsWith(".litertlm") || fileName.endsWith(".bin") || fileName.endsWith(".tflite")) {
                    fileName
                } else {
                    "$fileName.litertlm"
                }

                val destinationFile = File(activity.filesDir, validFileName)
                // Copied beside the final name and moved into place only when accepted: a model already added is never overwritten.
                val staged = File(activity.filesDir, "$validFileName$STAGING_SUFFIX")

                val source = activity.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Could not open the model file")
                source.use { input ->
                    FileOutputStream(staged).use { output -> input.copyTo(output, COPY_BUFFER_BYTES) }
                }
                if (addStaged(staged, destinationFile)) {
                    withContext(Dispatchers.Main) {
                        // A file added while a failure shows: its action turns to Try again (until the status changes).
                        replacedAfter = ServerStatusStore.current
                        host.appendLog(activity.getString(R.string.log_model_copied, destinationFile.name))
                    }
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

    /**
     * Inspects the [staged] copy and, when it is a model the app can run and no model has its id yet, moves it to [target] and adds it.
     * Any refusal deletes the staged file and says why; a file already in use is never touched. Returns whether the model was added.
     */
    private suspend fun addStaged(staged: File, target: File): Boolean = withContext(Dispatchers.IO) {
        val id = LoadedModel.idFromPath(target.absolutePath)
        if (registry.get(id) != null) {
            staged.delete()
            withContext(Dispatchers.Main) { host.ui.brief(activity.getString(R.string.model_already_added, id)) }
            return@withContext false
        }
        try {
            ModelInspector.validate(ModelInspector().inspect(staged.absolutePath))
        } catch (e: UnsupportedModelException) {
            Log.w(TAG, "The file is not a model the app can run", e)
            staged.delete()
            withContext(Dispatchers.Main) {
                host.appendLog(activity.getString(R.string.model_file_unsupported))
                host.ui.brief(activity.getString(R.string.model_file_unsupported))
            }
            return@withContext false
        }
        if (!staged.renameTo(target)) {
            staged.delete()
            throw java.io.IOException("Could not move the model file into place")
        }
        addToRegistry(target, announce = true)
    }

    /**
     * Adds [file] (a copy in the app's files) to the registry as a model kept loaded: its kind and inputs come from the file. A file
     * the app cannot run is deleted and said so ([announce]); a model with this id that is another file is refused. Returns whether
     * the model is in the registry afterwards.
     */
    private suspend fun addToRegistry(file: File, announce: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            val capabilities = ModelInspector().inspect(file.absolutePath)
            ModelInspector.validate(capabilities)
            val entry = checkNotNull(ModelRegistry.entryFor(file.absolutePath, file.length(), capabilities, backend.chosenBackend()))
            val existing = registry.get(entry.id)
            when {
                existing == null -> registry.add(entry.copy(keepLoaded = true))
                existing.path == entry.path -> registry.setKeepLoaded(entry.id, true)
                else -> throw DuplicateModelException(entry.id)
            }
            withContext(Dispatchers.Main) { host.render() }
            true
        } catch (e: UnsupportedModelException) {
            Log.w(TAG, "The file is not a model the app can run", e)
            if (announce) file.delete()
            withContext(Dispatchers.Main) {
                host.appendLog(activity.getString(R.string.model_file_unsupported))
                if (announce) host.ui.brief(activity.getString(R.string.model_file_unsupported))
            }
            false
        } catch (e: DuplicateModelException) {
            withContext(Dispatchers.Main) { host.ui.brief(activity.getString(R.string.model_already_added, e.id)) }
            false
        }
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
        private const val STAGING_SUFFIX = ".part"
        private const val KEY_MODEL_PATH = "model_path"
        private const val KEY_ANSWERED_NOTIFICATIONS = "explain_notifications_answered"
        private const val KEY_ANSWERED_BATTERY = "explain_battery_answered"
    }
}
