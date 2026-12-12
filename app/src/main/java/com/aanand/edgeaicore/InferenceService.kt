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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.EmptyCoroutineContext

class InferenceService : Service() {

    private val aiEngineManager = AiEngineManager()
    private lateinit var tokenManager: TokenManager
    private lateinit var conversationManager: ConversationManager
    private lateinit var openAIServer: OpenAIServer

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    /** The network mode of the running listener, or null when this instance has none. Written only on [LISTENER] (`bindServer`, `stopServer`); read elsewhere for decisions. */
    @Volatile private var boundAllowNetwork: Boolean? = null

    /** True when the last bind attempt failed and published port in use; cleared by the next bind that succeeds or needs no change (both on [LISTENER]). */
    @Volatile private var bindErrorPublished = false

    /** The running model's ready status, which a network rebind comes back to; dropped by a failure other than the port ([ServiceStatePolicy.keepsRunning]). */
    @Volatile private var lastRunning: ServerStatusSnapshot? = null

    /** Whether this instance has called `startForeground` (and not removed it since). */
    @Volatile private var inForeground = false

    override fun onCreate() {
        super.onCreate()
        tokenManager = TokenManager.getInstance(this)
        conversationManager = ConversationManager(
            context = this,
        )
        openAIServer = OpenAIServer(aiEngineManager, isValidToken = tokenManager::isValidToken)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand called with intent: $intent")
        val action = intent?.action
        if (action == ACTION_STOP) {
            // Another app may send this with startForegroundService; Android then needs startForeground before the stop.
            satisfyForegroundStart()
            // The listener stops on its own queue, after any bind queued before it; the main thread does not wait.
            LISTENER.dispatch(EmptyCoroutineContext, Runnable { stopServer() })
            ServerStatusStore.stop()
            broadcastStatus()
            getSharedPreferences(PREFS_NAME_SERVICE, Context.MODE_PRIVATE).edit().clear().apply()
            conversationManager.deleteAllConversations()
            leaveForeground()
            stopSelf()
            return START_NOT_STICKY
        }
        if (action == ACTION_SET_NETWORK) return onSetNetwork(startId)

        if (action == ACTION_PROBE_CONTEXT) return handleProbe(intent, startId)

        val prefs = getSharedPreferences(PREFS_NAME_SERVICE, Context.MODE_PRIVATE)
        var modelPath = intent?.getStringExtra(EXTRA_MODEL_PATH)
        var backend = intent?.getStringExtra(EXTRA_BACKEND)
        // 0 or absent means the model's default context size
        var speculativeValue = intent?.getStringExtra(EXTRA_SPECULATIVE_DECODING)
        var visionValue = intent?.getStringExtra(EXTRA_VISION_BACKEND)
        var audioValue = intent?.getStringExtra(EXTRA_AUDIO_BACKEND)
        var maxNumTokens = intent?.getIntExtra(EXTRA_MAX_NUM_TOKENS, 0)?.takeIf { it > 0 }

        // The same plan whatever started the service: the app's switch, a sticky restart (null intent), another app.
        // A process killed during a probe is not a crash loop of the model.
        val killedProbe = prefs.getInt(KEY_PROBE_PENDING_TOKENS, 0)
        val plan = ServiceStatePolicy.start(
            intentModel = modelPath != null,
            probeKilled = killedProbe > 0,
            crashLoop = prefs.getBoolean(KEY_CRASHED_DURING_INIT, false),
            savedModel = prefs.getString(KEY_SAVED_MODEL_PATH, null) != null,
        )
        ServerStatusStore.begin(this)
        if (plan.stops) return stopBeforeListening(plan, prefs, killedProbe)

        // A rejected new file keeps the running model, so remember what was stored for it before it is overwritten.
        // A probe empties the engine for its whole length and puts the model back, so it counts as loaded.
        val previous = if (modelPath != null && (aiEngineManager.isModelLoaded || aiEngineManager.probeInProgress)) savedModel(prefs) else null

        if (modelPath != null) {
            // Save to prefs for sticky restarts
            prefs.edit()
                .putString(KEY_SAVED_MODEL_PATH, modelPath)
                .putString(KEY_SAVED_BACKEND, backend ?: "GPU")
                .putInt(KEY_SAVED_MAX_NUM_TOKENS, maxNumTokens ?: 0)
                .putString(KEY_SAVED_SPECULATIVE, speculativeValue)
                .putString(KEY_SAVED_VISION_BACKEND, visionValue)
                .putString(KEY_SAVED_AUDIO_BACKEND, audioValue)
                .putBoolean(KEY_CRASHED_DURING_INIT, false) // Reset on new manual start
                .remove(KEY_PROBE_PENDING_TOKENS)
                .apply()
        } else {
            // A sticky restart (or a start with no extras): the saved model loads again.
            modelPath = prefs.getString(KEY_SAVED_MODEL_PATH, null)
            backend = prefs.getString(KEY_SAVED_BACKEND, "GPU")
            maxNumTokens = prefs.getInt(KEY_SAVED_MAX_NUM_TOKENS, 0).takeIf { it > 0 }
            speculativeValue = prefs.getString(KEY_SAVED_SPECULATIVE, null)
            visionValue = prefs.getString(KEY_SAVED_VISION_BACKEND, null)
            audioValue = prefs.getString(KEY_SAVED_AUDIO_BACKEND, null)
            Log.i(TAG, "Restored model path from prefs: $modelPath")
        }
        // LOAD has the intent's path and RESTORE the saved one, so a path is always there.
        val path = checkNotNull(modelPath)
        sendStatusBroadcast(StatusReason.LOADING_MODEL, getString(R.string.status_loading_model, LoadedModel.idFromPath(path)))

        enterForeground()

        // Bind after startForeground and the crash-loop check, before the model loads: on the listener queue, in the order
        // the commands arrive, so a network toggle sent after this start runs after this bind.
        val bound = serviceScope.async(LISTENER) { bindServer() }

        val finalBackend = backend ?: "GPU"
        if (SpeculativeDecodingOption.isUnknown(speculativeValue)) {
            Log.w(TAG, "Unknown speculative decoding setting, using ${SpeculativeDecodingOption.DEFAULT}")
        }
        val speculativeOption = SpeculativeDecodingOption.fromStored(speculativeValue)
        if (EncoderBackendOption.isUnknown(visionValue) || EncoderBackendOption.isUnknown(audioValue)) {
            Log.w(TAG, "Unknown encoder backend setting, using ${EncoderBackendOption.AUTO}")
        }
        val visionOption = EncoderBackendOption.fromStored(visionValue)
        val audioOption = EncoderBackendOption.fromStored(audioValue)

        serviceScope.launch {
            // Decided before the load's try, so this start's own load never counts: a loaded or loading model is never
            // torn down for a bind failure; with nothing in use the service stops (the error stays shown).
            if (!bound.await()) {
                stopAfterFailure(StatusReason.PORT_IN_USE)
                return@launch
            }
            var failure: StatusReason? = null
            try {
                val file = java.io.File(path)
                if (!file.exists()) {
                    Log.e(TAG, "Model file not found at: $path")
                    sendStatusBroadcast(StatusReason.MODEL_MISSING, getString(R.string.status_model_missing))
                    stopAfterFailure(StatusReason.MODEL_MISSING)
                    return@launch
                }

                // Claim the load and mark the potentially crashing region as one step: a probe's disarm clears the flag
                // only while no start is loading (see handleProbe).
                val claimed = synchronized(LOAD_LOCK) {
                    if (startLoading) false else { startLoading = true; markInitStarted(prefs); true }
                }
                if (!claimed) {
                    Log.i(TAG, "Model load already in progress, skipping duplicate request")
                    return@launch
                }

                Log.d(TAG, "Attempting to load model with backend: $finalBackend")
                sendStatusBroadcast(StatusReason.INITIALIZING, getString(R.string.status_initializing))

                withTimeout(AiEngineManager.LOAD_TIMEOUT_MS) {
                    aiEngineManager.loadModel(path, finalBackend, cacheDir.absolutePath, maxNumTokens, speculativeOption, visionOption, audioOption)
                }

                // The crash flag stays set through the readiness check: a GPU engine can load and still abort natively
                // on its first request, and a sticky restart must not retry it. It is cleared after the final check.
                Log.d(TAG, "loadModel returned. Starting readiness verification...")
                sendStatusBroadcast(StatusReason.VERIFYING, getString(R.string.status_verifying))

                // A GPU engine can load and still fail its first request (no OpenCL): give it fewer attempts,
                // then fall back to CPU instead of waiting out the full retry budget.
                var readinessError = verifyEngineReady()
                val fallbackBackend = if (readinessError != null) BackendFallbackPolicy.next(aiEngineManager.activeBackend ?: "") else null
                if (readinessError != null && fallbackBackend != null) {
                    Log.w(TAG, "GPU readiness failed, falling back to CPU: ${readinessError.message}")
                    sendStatusBroadcast(StatusReason.GPU_FALLBACK, getString(R.string.status_gpu_fallback))
                    markInitStarted(prefs)
                    withTimeout(AiEngineManager.LOAD_TIMEOUT_MS) { aiEngineManager.fallBackToCpu(path, cacheDir.absolutePath, maxNumTokens, speculativeOption, visionOption, audioOption) }
                    readinessError = verifyEngineReady()
                }
                // Whatever the check found, the process survived the load and the first requests.
                prefs.edit().putBoolean(KEY_CRASHED_DURING_INIT, false).apply()

                if (readinessError == null) {
                    val backendInUse = aiEngineManager.activeBackend ?: finalBackend
                    val mtp = aiEngineManager.activeSpeculativeMode?.let { getString(R.string.status_loaded_mtp_part, it.name.lowercase()) } ?: ""
                    val effective = aiEngineManager.effectiveMaxNumTokens
                    val ctx = if (effective != null && effective != maxNumTokens) getString(R.string.status_loaded_context_part, effective) else ""
                    val gpuNote = if (aiEngineManager.fellBackFromGpu) getString(R.string.status_loaded_gpu_unavailable_part) else ""
                    val encoders = aiEngineManager.activeEncoders.describe()
                    val status = getString(R.string.status_loaded, "$backendInUse$gpuNote$mtp$ctx; $encoders")
                    val encodersInUse = aiEngineManager.activeEncoders
                    val runs = RunsWith(
                        backendInUse, aiEngineManager.activeSpeculativeMode?.name?.lowercase(),
                        encodersInUse.vision?.name, encodersInUse.audio?.name,
                    )
                    val reading = ContextReading.from(aiEngineManager.loadedModel, maxNumTokens, runs)
                    // What a rebind comes back to, also when the listener is down now.
                    lastRunning = ServerStatusSnapshot(StatusReason.RUNNING, status, reading)
                    // A rebind that failed while the model was loading must not be overwritten by READY: no listener is up.
                    if (bindErrorPublished) {
                        sendStatusBroadcast(StatusReason.PORT_IN_USE, getString(R.string.status_bind_failed), reading)
                    } else if (sendStatusBroadcast(StatusReason.RUNNING, status, reading)) {
                        // A bind that failed between the check and the publish must still show its error.
                        if (bindErrorPublished) sendStatusBroadcast(StatusReason.PORT_IN_USE, getString(R.string.status_bind_failed), reading)
                        // A fixed English line, whatever the UI says: scripts/device.sh waits for it.
                        val mtpLog = aiEngineManager.activeSpeculativeMode?.let { LOG_MTP_PART.format(it.name.lowercase()) } ?: ""
                        val ctxLog = if (ctx.isEmpty()) "" else LOG_CONTEXT_PART.format(effective)
                        val gpuLog = if (aiEngineManager.fellBackFromGpu) LOG_GPU_UNAVAILABLE_PART else ""
                        Log.i(TAG, LOG_MODEL_LOADED.format("$backendInUse$gpuLog$mtpLog$ctxLog; $encoders"))
                    }
                } else {
                    Log.e(TAG, "Model verification failed", readinessError)
                    sendStatusBroadcast(StatusReason.VERIFICATION_FAILED, getString(R.string.status_verification_failed))
                }

            } catch (e: UnsupportedModelException) {
                Log.e(TAG, "Unsupported model file", e)
                // A sticky restart must not retry a file known to be unusable: with a running model its settings come
                // back, otherwise the path is dropped.
                if (previous != null) {
                    // The previous model is still loaded, so its figures stay on the Server tab.
                    val keptReading = ContextReading.from(aiEngineManager.loadedModel, previous.maxNumTokens.takeIf { it > 0 }, lastRunning?.context?.runs)
                    if (bindErrorPublished) sendStatusBroadcast(StatusReason.PORT_IN_USE, getString(R.string.status_bind_failed), keptReading)
                    else sendStatusBroadcast(StatusReason.UNSUPPORTED_MODEL_KEPT, getString(R.string.status_unsupported_model_kept), keptReading)
                    prefs.edit {
                        putBoolean(KEY_CRASHED_DURING_INIT, false)
                        putString(KEY_SAVED_MODEL_PATH, previous.path)
                        putString(KEY_SAVED_BACKEND, previous.backend)
                        putInt(KEY_SAVED_MAX_NUM_TOKENS, previous.maxNumTokens)
                        putString(KEY_SAVED_SPECULATIVE, previous.speculative)
                        putString(KEY_SAVED_VISION_BACKEND, previous.vision)
                        putString(KEY_SAVED_AUDIO_BACKEND, previous.audio)
                    }
                } else {
                    sendStatusBroadcast(StatusReason.UNSUPPORTED_MODEL, getString(R.string.status_unsupported_model))
                    prefs.edit {
                        putBoolean(KEY_CRASHED_DURING_INIT, false)
                        remove(KEY_SAVED_MODEL_PATH)
                    }
                    failure = StatusReason.UNSUPPORTED_MODEL
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize in service", e)
                sendStatusBroadcast(StatusReason.LOAD_FAILED, getString(R.string.status_load_failed))
                // A caught exception is not a native crash, so the crash-loop flag is cleared.
                prefs.edit().putBoolean(KEY_CRASHED_DURING_INIT, false).apply()
                failure = StatusReason.LOAD_FAILED
            } finally {
                synchronized(LOAD_LOCK) { startLoading = false }
            }
            // After the finally, so this load no longer counts as in use: a server with no model is not left listening.
            failure?.let { stopAfterFailure(it) }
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
                aiEngineManager.probeContext(size,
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
                    sendStatusBroadcast(StatusReason.LOAD_FAILED, getString(R.string.status_load_failed))
                }
            } finally {
                broadcastProbe()
                val kind = ServerStatusStore.current.kind
                // A model the probe put back (or a load in progress) is never closed for a bind error shown meanwhile.
                val keep = kind == ServerStatus.STARTING || kind == ServerStatus.READY || aiEngineManager.isModelLoaded || startLoading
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
            ServerStatusStore.publishIfStill(this, current.reason, restarting.reason, restarting.detail, restarting.context)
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
            ServerStatusStore.publishIfStill(this, StatusReason.RESTARTING_FOR_NETWORK, running.reason, running.detail, running.context)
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
            val modelKept = aiEngineManager.isModelLoaded || aiEngineManager.probeInProgress
            val failure = ServiceStatePolicy.bindFailure(modelKept, lastRunning?.context, getString(R.string.status_bind_failed))
            sendStatusBroadcast(failure.reason, failure.detail, failure.context)
            return false
        }
    }

    /** True while a model is loaded, loading or being probed: a bind failure must not close it. */
    private fun modelInUse() = aiEngineManager.isModelLoaded || startLoading || aiEngineManager.probeInProgress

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
    private fun modelSettled() = aiEngineManager.isModelLoaded && !startLoading && !aiEngineManager.probeInProgress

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
    private fun markInitStarted(prefs: SharedPreferences) {
        prefs.edit(commit = true) { putBoolean(KEY_CRASHED_DURING_INIT, true) }
    }

    /** Runs the readiness ping on the loaded engine; fewer attempts on GPU, which may fall back to CPU. */
    private suspend fun verifyEngineReady(): Throwable? {
        val attempts = if (aiEngineManager.activeBackend == BackendFallbackPolicy.GPU) GPU_PING_ATTEMPTS else PING_ATTEMPTS
        return aiEngineManager.verifyReady(attempts) { attempt, error ->
            // Each attempt goes to logcat only; the status stays "Checking that the model answers…" through the attempts.
            if (error == null) Log.d(TAG, "Ping response (attempt $attempt): Success")
            else Log.d(TAG, "Ping failed (attempt $attempt): ${error.message}")
        }
    }

    /** The model settings stored for sticky restarts. */
    private class SavedModel(
        val path: String, val backend: String?, val maxNumTokens: Int, val speculative: String?, val vision: String?, val audio: String?
    )

    private fun savedModel(prefs: SharedPreferences): SavedModel? {
        val path = prefs.getString(KEY_SAVED_MODEL_PATH, null) ?: return null
        return SavedModel(
            path, prefs.getString(KEY_SAVED_BACKEND, null), prefs.getInt(KEY_SAVED_MAX_NUM_TOKENS, 0),
            prefs.getString(KEY_SAVED_SPECULATIVE, null), prefs.getString(KEY_SAVED_VISION_BACKEND, null),
            prefs.getString(KEY_SAVED_AUDIO_BACKEND, null)
        )
    }

    /**
     * Stores the status in [ServerStatusStore] and, if this instance is still the one allowed to report, tells the activity.
     * Returns whether it was stored; a report from a stopped or replaced instance is dropped.
     */
    private fun sendStatusBroadcast(reason: StatusReason, status: String, context: ContextReading? = null): Boolean {
        if (!ServerStatusStore.publish(this, reason, status, context)) return false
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
        LISTENER.dispatch(EmptyCoroutineContext, Runnable {
            if (serverMade) stopServer()
            runBlocking { aiEngineManager.closeWhenIdle(ENGINE_CLOSE_WAIT_MS) }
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
        val look = ServingNotification.look(ServerStatusStore.current.reason, NetworkSetting.get(this))
        val channelId = getString(R.string.notification_channel_id)
        val open = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_SHOW_SERVER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val press = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(look.title))
            .setContentText(getString(look.line))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(press)
            .setOngoing(true)
            .build()
    }

    /** Re-posts the notification with the words for the status now stored and the network setting, only while it is showing. */
    private fun updateNotificationLine() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.activeNotifications.any { it.id == NOTIFICATION_ID }) manager.notify(NOTIFICATION_ID, createNotification())
    }

    companion object {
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
        private const val PING_ATTEMPTS = 10
        private const val GPU_PING_ATTEMPTS = 2
        private const val KEY_CRASHED_DURING_INIT = "crashed_during_init"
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
