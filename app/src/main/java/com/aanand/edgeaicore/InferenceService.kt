package com.aanand.edgeaicore

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.EmptyCoroutineContext

class InferenceService : Service() {

    private lateinit var registry: ModelRegistry
    private lateinit var host: ModelHost
    private lateinit var memory: MemoryReader

    /** Serves "Model not loaded" while no chat model is ready; never loaded itself. */
    private val idleChat = AiEngineManager()
    private lateinit var tokenManager: TokenManager
    private lateinit var conversationManager: ConversationManager
    private lateinit var openAIServer: OpenAIServer

    /** The opt-in sealed link to the owner's gateway ([CourierLink]); started and stopped only on [LISTENER]. */
    private lateinit var courier: CourierLink

    /** What the service does when the link's state changes ([CourierStatusReactions]); every reaction only posts. */
    private val courierReactions = CourierStatusReactions(
        announce = { sendBroadcast(Intent(ACTION_COURIER_UPDATE).setPackage(packageName)) },
        // a final state was newly reached and switched Courier off: the link stops now, on the listener queue
        recheck = { evaluateCourier() },
        // posted to the service scope, never run on the link's thread
        refreshNotification = {
            serviceScope.launch {
                if (inForeground && ServerStatusStore.current.kind != ServerStatus.OFF) updateNotificationLine()
            }
        },
    )

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    /** The network mode of the running listener, or null when this instance has none. Written only on [LISTENER] (`bindServer`, `stopServer`); read elsewhere for decisions. */
    @Volatile private var boundAllowNetwork: Boolean? = null

    /** True when the last bind attempt failed and published port in use; cleared by the next bind that succeeds or needs no change (both on [LISTENER]). */
    @Volatile private var bindErrorPublished = false

    /** The running model's ready status, which a network rebind comes back to; dropped by a failure other than the port ([ServiceStatePolicy.keepsRunning]). */
    @Volatile private var lastRunning: ServerStatusSnapshot? = null

    /** Whether this instance has called `startForeground` (and not removed it since). */
    @Volatile private var inForeground = false

    /** A model's state changed: the status carries the new lines, so the Server tab's rows and the notification follow at once. */
    private val modelListener: (List<ModelEntry>) -> Unit = {
        refreshModelLines()
        // A model became ready or went: the Courier link starts, stops or waits (CourierPolicy).
        evaluateCourier()
    }

    override fun onCreate() {
        super.onCreate()
        tokenManager = TokenManager.getInstance(this)
        conversationManager = ConversationManager(
            context = this,
        )
        registry = ModelRegistry.getInstance(this)
        memory = MemoryReader.of(this)
        host = ModelHost(registry, memory)
        // A new instance holds no engine: states a former instance left behind are not loaded models.
        registry.resetStates()
        registry.addListener(modelListener)
        // Chat requests choose their model by id; health and load read the models that are ready; the model list shows every ready model.
        openAIServer = OpenAIServer(
            chatSource = { host.primaryChat() ?: idleChat },
            router = ModelRouter.of(host),
            modelsSource = host::readyModels,
            isValidToken = tokenManager::isValidToken
        )
        // The token is read from TokenManager at every request and never copied; the models are the ones ready now.
        courier = CourierLink(
            setting = { CourierSetting.get(this) },
            factory = AndroidCourierSourceFactory(
                context = this,
                token = { tokenManager.getAllTokens().firstOrNull() },
                models = { CourierModels.heartbeatModels(host.readyModels()) },
            ),
            network = ConnectivityNetworkWatcher(this),
            holdStore = PrefsCourierHoldStore(this),
            switchOff = { CourierSetting.switchOffFromService(this) },
            scheduleRetry = { delayMs ->
                val job = serviceScope.launch { delay(delayMs); evaluateCourier() }
                val cancel: () -> Unit = { job.cancel() }
                cancel
            },
            onStatus = courierReactions::onStatus,
        )
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand called with intent: $intent")
        val action = intent?.action
        if (action == ACTION_STOP) {
            // Another app may send this with startForegroundService; Android then needs startForeground before the stop.
            satisfyForegroundStart()
            // The listener stops on its own queue, after any bind queued before it; the main thread does not wait.
            LISTENER.dispatch(EmptyCoroutineContext, Runnable {
                // Courier first: no request may reach a server that is going down
                courier.shutdown()
                stopServer()
            })
            ServerStatusStore.stop()
            // Off until the person runs the server again: a start with no model extras does not bring the kept models back.
            getSharedPreferences(PREFS_NAME_SERVICE, Context.MODE_PRIVATE).edit().clear().putBoolean(KEY_STOPPED, true).apply()
            registry.resetStates()
            broadcastStatus()
            conversationManager.deleteAllConversations()
            leaveForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_SET_NETWORK) return onSetNetwork(startId)

        if (action == ACTION_APPLY_COURIER) return onApplyCourier(startId)

        if (action == ACTION_PROBE_CONTEXT) return handleProbe(intent, startId)

        if (action == ACTION_UNLOAD_MODEL) return handleModelCommand(intent, startId)

        val prefs = getSharedPreferences(PREFS_NAME_SERVICE, Context.MODE_PRIVATE)
        // 3.0.0 kept one saved model in these prefs; it becomes one registry entry, once.
        registry.migrateLegacy(savedModel(prefs)) { legacyEntry(it) }
        clearLegacyKeys(prefs)
        val modelPath = intent?.getStringExtra(EXTRA_MODEL_PATH)
        val keepOthers = intent?.getBooleanExtra(EXTRA_KEEP_OTHER_MODELS, false) == true
        // The explicit start of the kept models (the Run server switch) and a start with a model both end the stopped state.
        if (modelPath != null || action == ACTION_START_SERVER) prefs.edit().remove(KEY_STOPPED).apply()
        val stopped = prefs.getBoolean(KEY_STOPPED, false)

        // The same plan whatever started the service: the app's switch, a sticky restart (null intent), another app.
        // A process killed during a probe is not a crash loop of the model.
        val killedProbe = prefs.getInt(KEY_PROBE_PENDING_TOKENS, 0)
        val crashFlag = prefs.getBoolean(KEY_CRASHED_DURING_INIT, false)
        val kept = registry.keepLoaded()
        // The model whose load the process died in is put aside; the others still load.
        val crashedId = prefs.getString(KEY_CRASHED_MODEL_ID, null) ?: if (crashFlag) kept.singleOrNull()?.id else null
        val loadable = if (stopped) emptyList() else kept.filter { it.id != crashedId }
        val plan = ServiceStatePolicy.start(
            intentModel = modelPath != null,
            probeKilled = killedProbe > 0,
            crashLoop = crashFlag && loadable.isEmpty(),
            keepLoaded = loadable.size,
        )
        ServerStatusStore.begin(this)
        if (plan.stops) return stopBeforeListening(plan, prefs, killedProbe)

        if (modelPath != null) {
            // A manual start resets the crash guard.
            prefs.edit().putBoolean(KEY_CRASHED_DURING_INIT, false).remove(KEY_CRASHED_MODEL_ID).remove(KEY_PROBE_PENDING_TOKENS).apply()
        } else if (crashFlag && crashedId != null) {
            Log.e(TAG, "The last start died while loading a model; it is put aside and the others load")
            prefs.edit().putBoolean(KEY_CRASHED_DURING_INIT, false).remove(KEY_CRASHED_MODEL_ID).apply()
            registry.setKeepLoaded(crashedId, false)
            registry.setState(crashedId, EntryState.FAILED, getString(R.string.model_reason_crashed))
        }
        val loadingId = if (modelPath != null) LoadedModel.idFromPath(modelPath) else loadable.first().id
        // A start while a model already serves (Try again) keeps the server Ready.
        if (!host.anyReady()) sendStatusBroadcast(StatusReason.LOADING_MODEL, getString(R.string.status_loading_model, loadingId))

        enterForeground()

        // Bind after startForeground and the crash-loop check, before the model loads: on the listener queue, in the order
        // the commands arrive, so a network toggle sent after this start runs after this bind.
        val bound = serviceScope.async(LISTENER) { bindServer() }

        val request = if (modelPath != null) IntentModel(
            path = modelPath,
            backend = intent?.getStringExtra(EXTRA_BACKEND) ?: ModelEntry.DEFAULT_BACKEND,
            maxNumTokens = intent?.getIntExtra(EXTRA_MAX_NUM_TOKENS, 0)?.takeIf { it > 0 },
            speculative = intent?.getStringExtra(EXTRA_SPECULATIVE_DECODING),
            vision = intent?.getStringExtra(EXTRA_VISION_BACKEND),
            audio = intent?.getStringExtra(EXTRA_AUDIO_BACKEND),
            keepOthers = keepOthers
        ) else null
        if (request != null) {
            if (SpeculativeDecodingOption.isUnknown(request.speculative)) {
                Log.w(TAG, "Unknown speculative decoding setting, using ${SpeculativeDecodingOption.DEFAULT}")
            }
            if (EncoderBackendOption.isUnknown(request.vision) || EncoderBackendOption.isUnknown(request.audio)) {
                Log.w(TAG, "Unknown encoder backend setting, using ${EncoderBackendOption.AUTO}")
            }
        }
        val restoreIds = loadable.map { it.id }

        serviceScope.launch {
            // Decided before the load's try, so this start's own load never counts: a loaded or loading model is never
            // torn down for a bind failure; with nothing in use the service stops (the error stays shown).
            if (!bound.await()) {
                stopAfterFailure(StatusReason.PORT_IN_USE)
                return@launch
            }
            var failure: StatusReason? = null
            try {
                if (request != null && !java.io.File(request.path).exists()) {
                    Log.e(TAG, "Model file not found at: ${request.path}")
                    sendStatusBroadcast(StatusReason.MODEL_MISSING, getString(R.string.status_model_missing))
                    stopAfterFailure(StatusReason.MODEL_MISSING)
                    return@launch
                }

                // Claim the load: a probe's disarm clears the crash flag only while no start is loading (see handleProbe).
                val claimed = synchronized(LOAD_LOCK) { if (startLoading) false else { startLoading = true; true } }
                if (!claimed) {
                    Log.i(TAG, "Model load already in progress, skipping duplicate request")
                    return@launch
                }

                // A rejected new file keeps what runs: its entry is made only after the file passed inspection.
                // A start with a model loads it first, then the other kept-loaded models that are not loaded yet.
                val intentId = request?.let { prepareIntentEntry(it) }
                val ids = if (intentId != null) {
                    listOf(intentId) + registry.keepLoaded().map { it.id }.filter { it != intentId && it != crashedId }
                } else restoreIds
                failure = loadEntries(ids, prefs, reloadId = intentId)
            } catch (e: UnsupportedModelException) {
                Log.e(TAG, "Unsupported model file", e)
                if (host.anyReady() || primaryProbeInProgress()) {
                    // The running model is still loaded, so its figures stay on the Server tab.
                    val keptReading = readingOfPrimary(lastRunning?.context?.runs)
                    if (bindErrorPublished) sendStatusBroadcast(StatusReason.PORT_IN_USE, getString(R.string.status_bind_failed), keptReading)
                    else sendStatusBroadcast(StatusReason.UNSUPPORTED_MODEL_KEPT, getString(R.string.status_unsupported_model_kept), keptReading)
                } else {
                    sendStatusBroadcast(StatusReason.UNSUPPORTED_MODEL, getString(R.string.status_unsupported_model))
                    failure = StatusReason.UNSUPPORTED_MODEL
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize in service", e)
                sendStatusBroadcast(StatusReason.LOAD_FAILED, getString(R.string.status_load_failed))
                // A caught exception is not a native crash, so the crash-loop flag is cleared.
                prefs.edit().putBoolean(KEY_CRASHED_DURING_INIT, false).remove(KEY_CRASHED_MODEL_ID).apply()
                failure = StatusReason.LOAD_FAILED
            } finally {
                synchronized(LOAD_LOCK) { startLoading = false }
            }
            // After the finally, so this load no longer counts as in use: a server with no model is not left listening.
            failure?.let { stopAfterFailure(it) }
        }

        return START_STICKY
    }

    /** What a start's extras say about the model to load. */
    private class IntentModel(
        val path: String, val backend: String, val maxNumTokens: Int?, val speculative: String?, val vision: String?, val audio: String?,
        val keepOthers: Boolean
    )

    /**
     * Inspects the file of a start with a model and makes its entry: a new file is added, a file already added (same id) keeps
     * its entry with the new settings. Without [IntentModel.keepOthers] the Server tab's one-model list holds: any other chat
     * model is unloaded first (as loading a new model replaced the old one before), embedding models are left alone.
     *
     * @return the entry's id
     * @throws UnsupportedModelException when the file is not a model the app can serve
     */
    private suspend fun prepareIntentEntry(request: IntentModel): String {
        val capabilities = ModelInspector().inspect(request.path)
        ModelInspector.validate(capabilities)
        val size = java.io.File(request.path).length()
        val made = checkNotNull(ModelRegistry.entryFor(request.path, size, capabilities, request.backend))
        val entry = made.copy(
            keepLoaded = true, maxNumTokens = request.maxNumTokens, speculative = request.speculative,
            visionBackend = request.vision, audioBackend = request.audio
        )
        val existing = registry.get(entry.id)
        // Another file with the same id is never a silent overwrite.
        if (existing != null && existing.path != entry.path) throw DuplicateModelException(entry.id)
        registry.upsert(entry.copy(state = existing?.state ?: EntryState.UNLOADED, failureReason = null))
        if (!request.keepOthers && entry.kind == EntryKind.CHAT) {
            val others = registry.snapshot().filter { it.kind == EntryKind.CHAT && it.id != entry.id }
            // The new model replaces them only when it would fit once they are gone; a refusal unloads nothing, so the load
            // below is refused by the same rule and what runs keeps running.
            val loadedKept = registry.snapshot().filter { it.state == EntryState.READY && it.kind == EntryKind.EMBEDDING }
            if (existing?.state == EntryState.READY || !MemoryPolicy.cannotFit(memory.totalBytes(), loadedKept, listOf(entry))) {
                for (other in others) {
                    host.unload(other.id)
                    registry.setKeepLoaded(other.id, false)
                }
            }
        }
        return entry.id
    }

    /**
     * Loads [ids] one after the other; each failure is that model's alone ([EntryState.FAILED]) and the rest still load.
     * Publishes the server status at the end: Running while at least one model is READY, otherwise the last failure.
     * Returns the failure that should stop the service, or null.
     */
    private suspend fun loadEntries(ids: List<String>, prefs: SharedPreferences, reloadId: String?): StatusReason? {
        var lastFailure: Exception? = null
        var publishedReady = false
        for (id in ids) {
            val entry = registry.get(id) ?: continue
            // Once one model is ready the server is Ready (the others' rows say where they stand); the steps are for the first.
            if (!host.anyReady()) sendStatusBroadcast(StatusReason.LOADING_MODEL, getString(R.string.status_loading_model, entry.id))
            val hooks = LoadHooks(
                onStep = { step ->
                    if (!host.anyReady()) when (step) {
                        LoadStep.INITIALIZING -> sendStatusBroadcast(StatusReason.INITIALIZING, getString(R.string.status_initializing))
                        LoadStep.VERIFYING -> sendStatusBroadcast(StatusReason.VERIFYING, getString(R.string.status_verifying))
                        LoadStep.GPU_FALLBACK -> sendStatusBroadcast(StatusReason.GPU_FALLBACK, getString(R.string.status_gpu_fallback))
                    }
                },
                // The crash flag stays set through the readiness check: a GPU engine can load and still abort natively
                // on its first request, and a sticky restart must not retry it. It names the model, so the others still load.
                armGuard = { markInitStarted(prefs, it) },
                disarmGuard = { prefs.edit().putBoolean(KEY_CRASHED_DURING_INIT, false).remove(KEY_CRASHED_MODEL_ID).apply() }
            )
            try {
                host.load(id, cacheDir.absolutePath, hooks, reload = id == reloadId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
                // A file the app cannot run is not tried again on the next start.
                if (e is UnsupportedModelException) registry.setKeepLoaded(id, false)
            }
            // The first model that is ready makes the server Ready, while the next ones still load.
            if (host.anyReady() && !publishedReady) { publishAfterLoad(lastFailure); publishedReady = true }
        }
        return publishAfterLoad(lastFailure)
    }

    private fun publishAfterLoad(lastFailure: Exception?): StatusReason? {
        if (!host.anyReady()) {
            val (reason, detail) = when (lastFailure) {
                is UnsupportedModelException -> StatusReason.UNSUPPORTED_MODEL to getString(R.string.status_unsupported_model)
                is java.io.FileNotFoundException -> StatusReason.MODEL_MISSING to getString(R.string.status_model_missing)
                is ReadinessFailedException -> StatusReason.VERIFICATION_FAILED to getString(R.string.status_verification_failed)
                is MemoryShortException -> StatusReason.LOAD_FAILED to getString(R.string.status_memory_short)
                else -> StatusReason.LOAD_FAILED to getString(R.string.status_load_failed)
            }
            Log.e(TAG, "No model is ready: ${reason.name}")
            sendStatusBroadcast(reason, detail)
            // A model that loaded but did not answer leaves the server up, as before; any other failure stops an idle service.
            return reason.takeIf { it != StatusReason.VERIFICATION_FAILED }
        }
        val primary = host.primaryChat()
        val ready = registry.snapshot().firstOrNull { it.state == EntryState.READY } ?: return null
        val backendInUse = primary?.activeBackend ?: host.embeddingManager(ready.id)?.activeBackend ?: ready.backend
        val encoders = primary?.activeEncoders ?: EncoderSummary()
        val mtpMode = primary?.activeSpeculativeMode
        val mtp = mtpMode?.let { getString(R.string.status_loaded_mtp_part, it.name.lowercase()) } ?: ""
        val requestedTokens = host.primaryChatEntry()?.maxNumTokens
        val effective = primary?.effectiveMaxNumTokens
        val ctx = if (effective != null && effective != requestedTokens) getString(R.string.status_loaded_context_part, effective) else ""
        val fell = (primary?.fellBackFromGpu ?: host.embeddingManager(ready.id)?.fellBackFromGpu) == true
        val gpuNote = if (fell) getString(R.string.status_loaded_gpu_unavailable_part) else ""
        val encodersText = encoders.describe()
        val status = getString(R.string.status_loaded, "$backendInUse$gpuNote$mtp$ctx; $encodersText")
        val reading = primary?.let { ContextReading.from(it.loadedModel, requestedTokens, RunsWith(backendInUse, mtpMode?.name?.lowercase(), encoders.vision?.name, encoders.audio?.name)) }
        // What a rebind comes back to, also when the listener is down now.
        lastRunning = ServerStatusSnapshot(StatusReason.RUNNING, status, reading, currentModelLines())
        evaluateCourier()
        // A rebind that failed while the model was loading must not be overwritten by READY: no listener is up.
        if (bindErrorPublished) {
            sendStatusBroadcast(StatusReason.PORT_IN_USE, getString(R.string.status_bind_failed), reading)
        } else if (sendStatusBroadcast(StatusReason.RUNNING, status, reading)) {
            // A bind that failed between the check and the publish must still show its error.
            if (bindErrorPublished) sendStatusBroadcast(StatusReason.PORT_IN_USE, getString(R.string.status_bind_failed), reading)
            // A fixed English line, whatever the UI says: scripts/device.sh waits for it.
            val mtpLog = mtpMode?.let { LOG_MTP_PART.format(it.name.lowercase()) } ?: ""
            val ctxLog = if (ctx.isEmpty()) "" else LOG_CONTEXT_PART.format(effective)
            val gpuLog = if (fell) LOG_GPU_UNAVAILABLE_PART else ""
            Log.i(TAG, LOG_MODEL_LOADED.format("$backendInUse$gpuLog$mtpLog$ctxLog; $encodersText"))
        }
        return null
    }

    /** The reading of the model the one-model API serves, or null when no chat model is ready. */
    private fun readingOfPrimary(runs: RunsWith?): ContextReading? {
        val primary = host.primaryChat() ?: return null
        return ContextReading.from(primary.loadedModel, host.primaryChatEntry()?.maxNumTokens, runs)
    }

    private fun primaryProbeInProgress() = host.chatManagers().any { it.probeInProgress }

    private fun currentModelLines(): List<ModelLine> = registry.snapshot().map {
        ModelLine.of(it, host.chatManager(it.id)?.activeBackend ?: host.embeddingManager(it.id)?.activeBackend)
    }

    /**
     * Publishes the stored status again with the models' states as they are now, when they differ (the reason and detail stay,
     * and a status someone else published meanwhile is never overwritten).
     */
    private fun refreshModelLines() {
        if (!::host.isInitialized) return
        val current = ServerStatusStore.current
        val lines = currentModelLines()
        if (lines == current.models || current.kind == ServerStatus.OFF) return
        if (ServerStatusStore.publishIfStill(this, current.reason, current.reason, current.detail, current.context, lines)) broadcastStatus()
    }

    /** The 3.0.0 saved-model keys are gone once the registry holds the model. */
    private fun clearLegacyKeys(prefs: SharedPreferences) {
        if (!prefs.contains(KEY_SAVED_MODEL_PATH) && !prefs.contains(KEY_SAVED_BACKEND)) return
        prefs.edit {
            remove(KEY_SAVED_MODEL_PATH); remove(KEY_SAVED_BACKEND); remove(KEY_SAVED_MAX_NUM_TOKENS)
            remove(KEY_SAVED_SPECULATIVE); remove(KEY_SAVED_VISION_BACKEND); remove(KEY_SAVED_AUDIO_BACKEND)
        }
    }

    /**
     * Unloads one model by id (the model pages ask for it): only that model's engine closes, once its requests finish; the
     * entry stays. Removing is not an intent (this service is exported in debug builds): the app removes an unloaded entry itself
     * ([ModelRegistry.remove], then [ModelEntry.deleteOwnCopy]). When nothing is left in use afterwards the server stops with
     * "No model yet"; otherwise its status is read again.
     */
    private fun handleModelCommand(intent: Intent?, startId: Int): Int {
        satisfyForegroundStart()
        val id = intent?.getStringExtra(EXTRA_MODEL_ID)
        val wasRunning = ServerStatusStore.current.kind != ServerStatus.OFF
        serviceScope.launch {
            try {
                if (id != null && registry.get(id) != null) {
                    host.unload(id)
                    if (wasRunning) {
                        if (!host.anyInUse() && !startLoading) {
                            sendStatusBroadcast(StatusReason.NO_MODEL, getString(R.string.status_no_model))
                            leaveForeground()
                            stopSelfResult(startId)
                        } else {
                            if (host.anyReady()) publishAfterLoad(null) else broadcastStatus()
                        }
                    }
                } else {
                    Log.w(TAG, "Ignoring a model command without a known model")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "A model command failed", e)
            } finally {
                // A service this command created, with nothing running, ends again with its notification.
                if (!wasRunning) {
                    leaveForeground()
                    stopSelfResult(startId)
                }
            }
        }
        return START_STICKY
    }

    /**
     * A start with nothing to load (no model, a crash loop, a probe that killed the process): it publishes the plan's
     * [StartPlan.stopReason] and stops before anything listens. Android needs `startForeground` after
     * `startForegroundService`, so the notification is posted and removed at once.
     */
    private fun stopBeforeListening(plan: StartPlan, prefs: SharedPreferences, killedProbe: Int): Int {
        enterForeground()
        val detail = when (plan) {
            StartPlan.PROBE_KILLED -> {
                Log.e(TAG, "The process ended during a context probe at $killedProbe tokens. Aborting service start.")
                prefs.edit(commit = true) {
                    remove(KEY_PROBE_PENDING_TOKENS)
                    putBoolean(KEY_CRASHED_DURING_INIT, false)
                }
                ContextProbeStore.recordKilled(ContextProbeResult.killed(killedProbe))
                getString(R.string.status_probe_killed)
            }
            StartPlan.CRASH_LOOP -> {
                Log.e(TAG, "Detected crash loop during previous initialization. Aborting service start.")
                // Which model it was is shown beside it; the guard stays set, as before, until a manual start.
                (prefs.getString(KEY_CRASHED_MODEL_ID, null) ?: registry.keepLoaded().singleOrNull()?.id)
                    ?.takeIf { registry.get(it) != null }?.let { registry.setState(it, EntryState.FAILED, getString(R.string.model_reason_crashed)) }
                getString(R.string.status_crash_loop)
            }
            StartPlan.NO_MODEL -> {
                Log.w(TAG, "Started with no model to load; stopping")
                getString(R.string.status_no_model)
            }
            StartPlan.LOAD, StartPlan.RESTORE -> error("$plan loads a model; it does not stop")
        }
        sendStatusBroadcast(checkNotNull(plan.stopReason), detail)
        if (plan == StartPlan.PROBE_KILLED) broadcastProbe()
        leaveForeground()
        stopSelf()
        return START_NOT_STICKY
    }

    /** Shows the foreground notification; every path that starts the service this way calls it first (Android requires it). */
    private fun enterForeground() {
        val notification = createNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        inForeground = true
    }

    /**
     * A context probe asked for by the app's own button (see [ContextProbeStore]): it changes no status and starts no
     * server. The intent carries the claim token the button took; a foreign or stale intent finds no claim and does nothing.
     * A service the intent created (nothing running) stops again, so no notification stays with no server.
     */
    private fun handleProbe(intent: Intent?, startId: Int): Int {
        enterForeground()
        val tokens = intent?.getIntExtra(EXTRA_PROBE_TOKENS, 0) ?: 0
        val claim = intent?.getLongExtra(EXTRA_PROBE_CLAIM, 0L) ?: 0L
        val prefs = getSharedPreferences(PREFS_NAME_SERVICE, Context.MODE_PRIVATE)
        val runner = ContextProbeRunner(
            probe = { size ->
                val primary = host.primaryChat()
                if (primary == null) ContextProbeResult.refused(size, ProbeOutcome.REFUSED_NO_MODEL)
                else primary.probeContext(size,
                    armGuard = { armProbeGuard(prefs, it) },
                    disarmGuard = { disarmProbeGuard(prefs) })
            },
            status = { ServerStatusStore.current.kind },
            loading = { startLoading }
        )
        val job = serviceScope.launch {
            try {
                val result = if (tokens > 0 && claim > 0) runner.run(claim, tokens) else null
                if (result == null) Log.w(TAG, "Ignoring a context probe intent without a size or without the app's claim")
                if (result != null) {
                    Log.i(TAG, "Context probe result: ${result.outcome}, requested=${result.requested}, effective=${result.effective}, restored=${result.restored}")
                }
                // A probe that could not put the model back leaves nothing loaded: say so unless something else has already.
                if (result != null && result.outcome != ProbeOutcome.REFUSED_BUSY && result.outcome != ProbeOutcome.REFUSED_NO_MODEL &&
                    !result.restored && ServerStatusStore.current.kind == ServerStatus.READY
                ) {
                    host.primaryChatEntry()?.let { registry.setState(it.id, EntryState.FAILED, getString(R.string.model_reason_probe_not_restored)) }
                    sendStatusBroadcast(StatusReason.LOAD_FAILED, getString(R.string.status_load_failed))
                }
            } finally {
                broadcastProbe()
                val kind = ServerStatusStore.current.kind
                // A model the probe put back (or a load in progress) is never closed for a bind error shown meanwhile.
                val keep = kind == ServerStatus.STARTING || kind == ServerStatus.READY || host.anyReady() || startLoading
                if (!keep) {
                    leaveForeground()
                    stopSelfResult(startId)
                }
            }
        }
        // A stop can cancel the launch before its body runs: the claim must not stay held (a no-op once finished).
        job.invokeOnCompletion { ContextProbeStore.abandon(claim) }
        return START_STICKY
    }

    /**
     * Before a probe empties the engine: the crash-loop flag and the pending-probe marker go to disk (`commit()`), so a
     * native abort or a kill during the load is recognised by the next restart.
     */
    private fun armProbeGuard(prefs: SharedPreferences, tokens: Int) {
        synchronized(LOAD_LOCK) {
            prefs.edit(commit = true) {
                putBoolean(KEY_CRASHED_DURING_INIT, true)
                putInt(KEY_PROBE_PENDING_TOKENS, tokens)
            }
        }
    }

    /** After a probe: the marker goes, and so does the flag unless a start has set it for its own load meanwhile. */
    private fun disarmProbeGuard(prefs: SharedPreferences) {
        synchronized(LOAD_LOCK) {
            prefs.edit(commit = true) {
                remove(KEY_PROBE_PENDING_TOKENS)
                if (!startLoading) putBoolean(KEY_CRASHED_DURING_INIT, false)
            }
        }
    }

    /** Tells the activity a probe's result changed; it reads [ContextProbeStore]. */
    private fun broadcastProbe() {
        sendBroadcast(Intent(ACTION_PROBE_UPDATE).setPackage(packageName))
    }

    /**
     * The person changed "Allow other devices on the network" while a listener may be up. Only the HTTP server is rebound;
     * the model and the notification stay. The value is read from [NetworkSetting], never from the intent, so an outside
     * app sending this action can only re-apply the person's own setting. The rebind runs on [LISTENER], after any bind of
     * a start that arrived earlier, so the main thread never waits for the old listener to stop.
     */
    private fun onSetNetwork(startId: Int): Int {
        // Another app may send this with startForegroundService to an instance that is not running yet.
        satisfyForegroundStart()
        serviceScope.launch(LISTENER) { rebind(startId) }
        return START_STICKY
    }

    /**
     * The app's own screen changed the Courier setting, paired again or asked to try now. The value is read from
     * [CourierSetting], never from the intent, so an outside app sending this action can only re-apply the person's own
     * setting (the service is exported in debug builds). Runs on [LISTENER], after any bind queued before it. A service
     * this command created with nothing to serve ends again.
     */
    private fun onApplyCourier(startId: Int): Int {
        satisfyForegroundStart()
        serviceScope.launch(LISTENER) {
            courier.apply(listenerUp = boundAllowNetwork != null, modelReady = host.anyReady(), fromPerson = true)
            if (boundAllowNetwork == null && !modelInUse()) stopSelfResult(startId)
        }
        return START_STICKY
    }

    /** Re-checks whether the Courier link should run, on [LISTENER] (after the bind, never on the main thread). */
    private fun evaluateCourier() {
        if (!::courier.isInitialized) return
        serviceScope.launch(LISTENER) {
            courier.apply(listenerUp = boundAllowNetwork != null, modelReady = host.anyReady())
        }
    }

    /**
     * Runs on [LISTENER]. Over a running model it shows Starting ("Restarting to apply the network setting…") with the
     * model's context, listens again and comes back to the running status; during a load or a probe it rebinds silently.
     * A start that publishes meanwhile is never overwritten ([ServerStatusStore.publishIfStill]).
     */
    private fun rebind(startId: Int) {
        if (boundAllowNetwork == null && !modelInUse()) {
            // A fresh instance after a stop, or a stale error status, with no model loaded or loading: nothing to rebind.
            stopSelfResult(startId)
            return
        }
        val action = ServerBindPolicy.next(boundAllowNetwork, NetworkSetting.get(this))
        val running = lastRunning
        val current = ServerStatusStore.current
        val restarting = ServiceStatePolicy.rebindRestarting(action, running, current, modelSettled(), getString(R.string.status_restarting_network))
        val shown = restarting != null &&
            ServerStatusStore.publishIfStill(this, current.reason, restarting.reason, restarting.detail, restarting.context, currentModelLines())
        if (shown) broadcastStatus()
        if (!bindServer()) {
            // The error stays shown. A loaded or loading model is never torn down for a bind failure: then the next toggle or
            // Try again retries the bind. With nothing in use the service stops, and only Try again (a start) retries. A start
            // or toggle that came after this one keeps the service (it decides itself).
            if (ServiceStatePolicy.stopsAfterFailure(StatusReason.PORT_IN_USE, ServerStatusStore.current, modelInUse())) {
                stopSelfResult(startId)
            }
            return
        }
        updateNotificationLine()
        if (shown && running != null &&
            ServerStatusStore.publishIfStill(this, StatusReason.RESTARTING_FOR_NETWORK, running.reason, running.detail, running.context, currentModelLines())
        ) {
            broadcastStatus()
        }
    }

    /**
     * Runs on [LISTENER] only. Makes the listener match [NetworkSetting] (start, restart or nothing, per
     * [ServerBindPolicy]). Returns false after publishing port in use when the bind failed; the old listener is stopped
     * before a restart binds, and a failed bind leaves the server down with the error shown (never the other mode).
     */
    private fun bindServer(): Boolean {
        val wanted = NetworkSetting.get(this)
        val action = ServerBindPolicy.next(boundAllowNetwork, wanted)
        if (action == BindAction.NONE) {
            bindErrorPublished = false
            return true
        }
        try {
            if (action == BindAction.RESTART) stopServer()
            openAIServer.start(wanted)
            boundAllowNetwork = wanted
            bindErrorPublished = false
            return true
        } catch (e: Exception) {
            boundAllowNetwork = null
            bindErrorPublished = true
            Log.e(TAG, "Could not bind the server (network allowed: $wanted)", e)
            val modelKept = host.anyInUse()
            val failure = ServiceStatePolicy.bindFailure(modelKept, lastRunning?.context, getString(R.string.status_bind_failed))
            sendStatusBroadcast(failure.reason, failure.detail, failure.context)
            return false
        }
    }

    /** True while a model is loaded, loading or being probed: a bind failure must not close it. */
    private fun modelInUse() = host.anyInUse() || startLoading

    /**
     * After a start's failure ([failure] was just published) the service stops unless the status has moved on from [failure]
     * (a later start published its own line) or a model is still in use; a missing model file stops it even then
     * ([ServiceStatePolicy.staysUpAfterFailure]). `stopSelf()`, not `stopSelfResult`, so a network
     * command that arrived during the load cannot keep a service with nothing to serve. Called from the load coroutine.
     */
    private fun stopAfterFailure(failure: StatusReason) {
        if (ServiceStatePolicy.stopsAfterFailure(failure, ServerStatusStore.current, modelInUse())) stopSelf()
    }

    /** A model is loaded and nothing is loading or probing it: a rebind may show the restart over it. */
    private fun modelSettled() = host.anyReady() && !startLoading && !primaryProbeInProgress()

    /** Runs on [LISTENER] only: `OpenAIServer.stop()` waits up to 3 s for the listener to stop. */
    private fun stopServer() {
        openAIServer.stop()
        boundAllowNetwork = null
    }

    /**
     * For a stop or a network command: when another app sent one with `startForegroundService` to an instance that has not
     * gone foreground, Android requires `startForeground` (and so a notification) before the service stops; the notification
     * is removed when the service stops. Called on the main thread from `onStartCommand`; it never blocks.
     */
    private fun satisfyForegroundStart() {
        if (inForeground) return
        try {
            enterForeground()
        } catch (e: IllegalStateException) {
            // Not allowed from the background (a plain startService): no foreground start is owed then.
            Log.w(TAG, "Could not enter the foreground for a stop or network command", e)
        }
    }

    /** Removes the foreground notification at once (a start that stops before anything listens). */
    private fun leaveForeground() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        inForeground = false
    }

    /**
     * Sets the crash-loop guard before a native model load. `commit()` is deliberate: the flag must be on disk before
     * the native code can abort the process, which `apply()` (asynchronous) would not guarantee.
     */
    private fun markInitStarted(prefs: SharedPreferences, modelId: String) {
        prefs.edit(commit = true) {
            putBoolean(KEY_CRASHED_DURING_INIT, true)
            putString(KEY_CRASHED_MODEL_ID, modelId)
        }
    }

    /**
     * Stores the status in [ServerStatusStore] and, if this instance is still the one allowed to report, tells the activity.
     * Returns whether it was stored; a report from a stopped or replaced instance is dropped.
     */
    private fun sendStatusBroadcast(reason: StatusReason, status: String, context: ContextReading? = null): Boolean {
        if (!ServerStatusStore.publish(this, reason, status, context, currentModelLines())) return false
        if (!ServiceStatePolicy.keepsRunning(reason)) lastRunning = null
        broadcastStatus()
        return true
    }

    /** Tells the activity the stored status changed; it reads the status from [ServerStatusStore]. */
    private fun broadcastStatus() {
        val intent = Intent(ACTION_STATUS_UPDATE)
        intent.setPackage(packageName)
        intent.putExtra(EXTRA_STATUS, ServerStatusStore.current.detail)
        sendBroadcast(intent)
        // The notification says what the headline says, so it follows every change of status.
        if (inForeground && ServerStatusStore.current.kind != ServerStatus.OFF) updateNotificationLine()
    }

    override fun onDestroy() {
        if (::registry.isInitialized) registry.removeListener(modelListener)
        // Going away: the notification is not re-posted for the Off status this reports.
        inForeground = false
        if (ServerStatusStore.end(this)) broadcastStatus()
        // Cancel all ongoing coroutines
        serviceScope.cancel()
        // Clean up conversations (tokens persist across restarts)
        if (::conversationManager.isInitialized) {
            conversationManager.shutdown()
        }
        // On the listener queue, after any bind already queued, so the main thread never waits and a new instance's bind
        // comes after this stop: first the server (no new requests, and running calls are cancelled, which stops native
        // decoding), then the engine once nothing is generating (bounded wait; the process is ending anyway).
        val serverMade = ::openAIServer.isInitialized
        val hostMade = ::host.isInitialized
        val courierMade = ::courier.isInitialized
        LISTENER.dispatch(EmptyCoroutineContext, Runnable {
            if (courierMade) courier.shutdown()
            if (serverMade) stopServer()
            if (hostMade) runBlocking { host.closeAll(ENGINE_CLOSE_WAIT_MS) }
        })
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? {
        Log.d(TAG, "onBind called")
        return null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channelId = getString(R.string.notification_channel_id)
            val channelName = getString(R.string.notification_channel_name)
            val channel = NotificationChannel(channelId, channelName, NotificationManager.IMPORTANCE_LOW)
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    /**
     * The notification: the family's chip, the words for the status now shown and "Allow other devices" ([ServingNotification]:
     * serving, starting or couldn't start) and a press that opens the app on the Server tab. Ongoing, with no buttons.
     */
    private fun createNotification(): Notification {
        val status = ServerStatusStore.current
        val models = status.models.filter { it.keepLoaded }
        val counted = if (status.kind == ServerStatus.READY) models.count { it.state == EntryState.READY } else models.size
        val look = ServingNotification.look(status.reason, NetworkSetting.get(this), counted, CourierStatusStore.current.reason)
        val channelId = getString(R.string.notification_channel_id)
        val open = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_SHOW_SERVER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val press = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(look.title))
            .setContentText(notificationText(look))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(press)
            .setOngoing(true)
            .build()
    }

    /** The line, with Courier's short addition after it while the link is on ([ServingNotification.Look.courier]). */
    private fun notificationText(look: ServingNotification.Look): String {
        val line = look.quantity?.let { resources.getQuantityString(look.line, it, it) } ?: getString(look.line)
        return look.courier?.let { "$line ${getString(it)}" } ?: line
    }

    /** Re-posts the notification with the words for the status now stored and the network setting, only while it is showing. */
    private fun updateNotificationLine() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.activeNotifications.any { it.id == NOTIFICATION_ID }) manager.notify(NOTIFICATION_ID, createNotification())
    }

    companion object {
        /** 3.0.0's saved model as a chat entry: its facts (inputs) are refreshed from the file when it loads. */
        private fun legacyEntry(legacy: LegacySavedModel): ModelEntry {
            val file = java.io.File(legacy.path)
            return ModelEntry(
                id = LoadedModel.idFromPath(legacy.path), kind = EntryKind.CHAT, path = legacy.path, sizeBytes = file.length(),
                backend = legacy.backend ?: ModelEntry.DEFAULT_BACKEND, keepLoaded = true,
                maxNumTokens = legacy.maxNumTokens.takeIf { it > 0 }, speculative = legacy.speculative,
                visionBackend = legacy.vision, audioBackend = legacy.audio
            )
        }

        /** 3.0.0's single saved model, if its keys are still there (read once, for the migration into the registry). */
        private fun savedModel(prefs: SharedPreferences): LegacySavedModel? {
            val path = prefs.getString(KEY_SAVED_MODEL_PATH, null) ?: return null
            return LegacySavedModel(
                path, prefs.getString(KEY_SAVED_BACKEND, null), prefs.getInt(KEY_SAVED_MAX_NUM_TOKENS, 0),
                prefs.getString(KEY_SAVED_SPECULATIVE, null), prefs.getString(KEY_SAVED_VISION_BACKEND, null),
                prefs.getString(KEY_SAVED_AUDIO_BACKEND, null)
            )
        }

        /**
         * Moves 3.0.0's one saved model into the registry, once (the service does it on a start, the Models tab when the app opens, so
         * an upgrade lists the model before the server has run). [uiPath] is the model path the 3.0.0 UI kept: used when the
         * service never saved one (a file picked and never started). A file that is gone is not migrated.
         */
        internal fun migrateLegacyModel(context: Context, registry: ModelRegistry, uiPath: String?) {
            val prefs = context.getSharedPreferences(PREFS_NAME_SERVICE, Context.MODE_PRIVATE)
            val saved = savedModel(prefs) ?: uiPath?.let { LegacySavedModel(it, null, 0, null, null, null) }
            registry.migrateLegacy(saved?.takeIf { java.io.File(it.path).exists() }) { legacyEntry(it) }
        }

        private const val TAG = "InferenceService"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "STOP"

        /** Asks for a context probe; only acted on when the app's own button holds the claim in [ContextProbeStore]. */
        const val ACTION_PROBE_CONTEXT = "com.aanand.edgeaicore.PROBE_CONTEXT"
        const val EXTRA_PROBE_TOKENS = "PROBE_TOKENS"
        const val EXTRA_PROBE_CLAIM = "PROBE_CLAIM"
        const val ACTION_PROBE_UPDATE = "com.aanand.edgeaicore.PROBE_UPDATE"

        /** The size of a probe in progress; present at the next restart only when the process died during it. */
        private const val KEY_PROBE_PENDING_TOKENS = "probe_pending_tokens"

        /**
         * The one place the listener starts and stops: a serial queue on the IO pool, shared by every instance, so its jobs run
         * one at a time in the order the main thread queued them (an old instance's stop before a new instance's bind).
         */
        private val LISTENER = Dispatchers.IO.limitedParallelism(1)

        /** Guards [startLoading] and the crash flag together; static because a stop and an immediate start use two service instances. */
        private val LOAD_LOCK = Any()
        @Volatile private var startLoading = false
        /** Runs the server with the models that are kept loaded (the Run server switch); carries no model. */
        const val ACTION_START_SERVER = "com.aanand.edgeaicore.START_SERVER"

        /** Unloads one model by [EXTRA_MODEL_ID]: its engine closes once its requests finish; the others keep serving. */
        const val ACTION_UNLOAD_MODEL = "com.aanand.edgeaicore.UNLOAD_MODEL"

        const val EXTRA_MODEL_ID = "MODEL_ID"

        /** On a start with [EXTRA_MODEL_PATH]: add the model beside the loaded ones instead of replacing the chat model. */
        const val EXTRA_KEEP_OTHER_MODELS = "KEEP_OTHER_MODELS"

        /**
         * Asks the service to apply the stored [CourierSetting] and the keys: switch the link on or off, or restart it after a
         * pairing or Try now. Carries no extras: the setting is read from the app's own prefs, never from the intent.
         */
        const val ACTION_APPLY_COURIER = "com.aanand.edgeaicore.APPLY_COURIER"

        /** Tells the activity the Courier link's state changed; it reads [CourierStatusStore]. */
        const val ACTION_COURIER_UPDATE = "com.aanand.edgeaicore.COURIER_UPDATE"

        /** Asks the service to rebind its listener to the stored [NetworkSetting]; carries no extras. */
        const val ACTION_SET_NETWORK = "SET_NETWORK"
        const val EXTRA_MODEL_PATH = "MODEL_PATH"
        const val EXTRA_BACKEND = "BACKEND"
        const val EXTRA_MAX_NUM_TOKENS = "MAX_NUM_TOKENS"
        private const val KEY_SAVED_MAX_NUM_TOKENS = "saved_max_num_tokens"
        const val EXTRA_SPECULATIVE_DECODING = "SPECULATIVE_DECODING"
        const val EXTRA_VISION_BACKEND = "VISION_BACKEND"
        const val EXTRA_AUDIO_BACKEND = "AUDIO_BACKEND"
        private const val KEY_SAVED_VISION_BACKEND = "saved_vision_backend"
        private const val KEY_SAVED_AUDIO_BACKEND = "saved_audio_backend"
        private const val KEY_SAVED_SPECULATIVE = "saved_speculative_decoding"
        const val ACTION_STATUS_UPDATE = "com.aanand.edgeaicore.STATUS_UPDATE"
        const val EXTRA_STATUS = "STATUS"
        const val ACTION_TOKEN_REQUEST = "com.aanand.edgeaicore.TOKEN_REQUEST"
        const val EXTRA_PACKAGE_NAME = "PACKAGE_NAME"
        private const val KEY_CRASHED_DURING_INIT = "crashed_during_init"

        /** The model a crashed load was loading, so the other models still load on the next start. */
        private const val KEY_CRASHED_MODEL_ID = "crashed_model_id"

        /** Set by a stop: a start with no model extras does not load the kept models until the server is run again. */
        private const val KEY_STOPPED = "stopped_by_user"
        private const val KEY_SAVED_MODEL_PATH = "saved_model_path"
        private const val ENGINE_CLOSE_WAIT_MS = 1000L
        private const val PREFS_NAME_SERVICE = "inference_service_prefs"
        private const val KEY_SAVED_BACKEND = "saved_backend"
        /** Logged when a load is ready; `scripts/device.sh` waits for "Model loaded successfully". */
        private const val LOG_MODEL_LOADED = "Model loaded successfully (%s)"
        private const val LOG_GPU_UNAVAILABLE_PART = ", GPU unavailable"
        private const val LOG_MTP_PART = ", MTP %s"
        private const val LOG_CONTEXT_PART = ", context %d"
    }
}
