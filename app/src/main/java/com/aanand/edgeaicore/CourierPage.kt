package com.aanand.edgeaicore

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.edit
import androidx.core.content.res.ResourcesCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.architanand.courier.SourceBundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import dev.architanand.console.views.R as ConsoleR
import java.text.NumberFormat
import java.time.ZoneId
import java.util.Locale

/** The part of the keys the page may show: ids and the fingerprint, never a key, a token or the scanned text. */
data class CourierKeysSummary(val sourceId: String, val hostname: String, val fingerprint: String)

/**
 * The Courier page under the Server tab (hand-off screens courier-*) and the Courier row in the Server tab's box. Pairs by the
 * Google code scanner, switches the link on and off, shows its state and asks in place before it replaces or forgets keys. It
 * only applies what [CourierPagePolicy] decides; [MainActivity.render] calls [render]. The Courier setting is written only here
 * (and by [CourierKeeper] for pairing and forgetting). The scanned text is a local in [onScanned], never a field, and nothing
 * here is put into saved instance state.
 */
class CourierPage(
    private val host: TabHost,
    private val batteryLauncher: ActivityResultLauncher<Intent>,
) {
    private val activity = host.activity
    private val keeper = CourierKeeper(
        store = AndroidCourierKeys.store(activity),
        setSetting = { CourierSetting.set(activity, it) },
        applyLink = ::applyService,
    )

    private val page: View = activity.findViewById(R.id.page_courier)
    private val rowCourier: View = activity.findViewById(R.id.row_courier)
    private val tvRowLine: TextView = activity.findViewById(R.id.tv_courier_row_line)
    private val tvWhat: TextView = activity.findViewById(R.id.tv_courier_what)
    private val stateLine: View = activity.findViewById(R.id.courier_state_line)
    private val ivLight: ImageView = activity.findViewById(R.id.iv_courier_light)
    private val tvState: TextView = activity.findViewById(R.id.tv_courier_state)
    private val dots: ViewGroup = activity.findViewById(R.id.courier_working_dots)
    private val tvAside: TextView = activity.findViewById(R.id.tv_courier_aside)
    private val noticeScan: View = activity.findViewById(R.id.notice_courier_scan)
    private val noticeState: View = activity.findViewById(R.id.notice_courier_state)
    private val cardBattery: View = activity.findViewById(R.id.card_courier_battery)
    private val confirmReplaceHost: View = activity.findViewById(R.id.confirm_replace_host)
    private val confirmReplace: ConfirmRowView = activity.findViewById(R.id.confirm_replace)
    private val btnPair: MaterialButton = activity.findViewById(R.id.btn_courier_pair)
    private val tvPairHint: TextView = activity.findViewById(R.id.tv_courier_pair_hint)
    private val switchCourier: MaterialSwitch = activity.findViewById(R.id.switch_courier)
    private val tvLine: TextView = activity.findViewById(R.id.tv_courier_line)
    private val boxFacts: View = activity.findViewById(R.id.box_courier_facts)
    private val facts: LinearLayout = activity.findViewById(R.id.courier_facts)
    private val keysSection: View = activity.findViewById(R.id.courier_keys)
    private val tvSource: TextView = activity.findViewById(R.id.tv_courier_source)
    private val tvHostname: TextView = activity.findViewById(R.id.tv_courier_hostname)
    private val tvFingerprint: TextView = activity.findViewById(R.id.tv_courier_fingerprint)
    private val boxForget: View = activity.findViewById(R.id.box_courier_forget)
    private val rowForget: View = activity.findViewById(R.id.row_courier_forget)
    private val confirmForgetHost: View = activity.findViewById(R.id.confirm_forget_host)
    private val confirmForget: ConfirmRowView = activity.findViewById(R.id.confirm_forget)
    private val mono: Typeface? = ResourcesCompat.getFont(activity, R.font.jetbrains_mono_regular)

    private var summary: CourierKeysSummary? = null
    private var scanning = false
    private var refusal: ScanRefusal? = null
    private var comparing = false
    private var awaitingBattery = false

    /** The parsed bundle of a re-enrolment while its question is asking; cleared when it is answered or the page is left. */
    private var pendingBundle: SourceBundle? = null
    private var shownFacts: List<Pair<String, String>> = emptyList()
    private var wasPaired = false

    private val tick = object : Runnable {
        override fun run() {
            if (page.visibility == View.VISIBLE) host.render()
        }
    }

    /** Wires the controls. Call once, with the page's views bound. */
    fun restore() {
        rowCourier.setOnClickListener { host.openCourier() }
        btnPair.setOnClickListener { startScan() }
        // A click, not a checked-change listener: the switch shows what the person chose until render() shows the state.
        switchCourier.setOnClickListener { setCourier(switchCourier.isChecked) }
        rowForget.setOnClickListener { askForget() }
        tvPairHint.text = withMono(activity.getString(R.string.courier_pair_hint, command()), command())
    }

    private fun command() = activity.getString(R.string.courier_command_pair)

    /** The keys changed or the app came back: read the ids and the fingerprint off the main thread. */
    fun refreshKeys() {
        if (!AndroidCourierKeys.hasKeys(activity)) {
            summary = null
            return host.render()
        }
        activity.lifecycleScope.launch {
            summary = withContext(Dispatchers.IO) {
                (keeper.stored() as? StoredKeys.Present)?.keys?.let { CourierKeysSummary(it.sourceId, it.hostname, it.fingerprint) }
            }
            host.render()
        }
    }

    /**
     * Debug builds only: a scanner is not available on every emulator, so the text of a code written to `files/courier-scan.txt` (only
     * `run-as` can write it) is handled as if the scanner had read it. The file is deleted first. Inert in a release build.
     */
    fun debugScanFromFile() {
        if (activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val file = File(activity.filesDir, DEBUG_SCAN_FILE)
        if (!file.isFile) return
        val text = file.readText()
        file.delete()
        onScanned(text)
    }

    /** The page was left (Back, a tab, the notification): what belongs to this visit goes. */
    fun leave() {
        refusal = null
        comparing = false
        pendingBundle = null
        confirmReplace.keep()
        confirmForget.keep()
        page.removeCallbacks(tick)
    }

    /** The battery exemption's system screen answered. */
    fun onBatteryResult(): Boolean {
        if (!awaitingBattery) return false
        awaitingBattery = false
        answerBattery()
        return true
    }

    fun render(server: ServerStatus) {
        val paired = AndroidCourierKeys.hasKeys(activity)
        if (paired && !wasPaired && summary == null) refreshKeys()
        if (!paired && wasPaired) {
            summary = null
            comparing = false
        }
        wasPaired = paired
        val prefs = activity.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val models = ModelRegistry.getInstance(activity).snapshot()
        val now = System.currentTimeMillis()
        val state = CourierPageState(
            paired = paired,
            setting = CourierSetting.get(activity),
            status = CourierStatusStore.current,
            server = server,
            modelAdded = models.isNotEmpty(),
            hasNetwork = hasNetwork(),
            batteryMissing = !(activity.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(activity.packageName),
            batteryAnswered = prefs.getBoolean(KEY_ANSWERED_BATTERY, false),
            batteryAwaiting = awaitingBattery,
            scanning = scanning,
            refusal = refusal,
            comparing = comparing,
            nowMs = now,
            lastConnectedMs = CourierStatusStore.lastConnectedMs,
        )
        val look = CourierPagePolicy.look(state)
        tvRowLine.text = rowLineText(look.rowLine, state, now)
        if (page.visibility != View.VISIBLE) {
            page.removeCallbacks(tick)
            return
        }
        apply(look, models, now)
        page.removeCallbacks(tick)
        if (look.aside is CourierAside.NextTry) page.postDelayed(tick, TICK_MS)
    }

    private fun apply(look: CourierPageLook, models: List<ModelEntry>, now: Long) {
        val ui = host.ui
        tvWhat.visibility = if (look.paired) View.GONE else View.VISIBLE

        stateLine.visibility = if (look.state == null) View.GONE else View.VISIBLE
        if (look.state != null) {
            ivLight.setImageLevel(look.light.level)
            ui.setLightPulsing(ivLight, look.light == CourierLight.WORKING)
            ui.setDotsWorking(dots, look.light == CourierLight.WORKING)
            tvState.text = activity.getString(stateWordRes(look.state))
            tvAside.text = when (val aside = look.aside) {
                CourierAside.None -> ""
                is CourierAside.Since -> activity.getString(R.string.courier_aside_since, CourierClock.format(aside.atMs, now, ZoneId.systemDefault()))
                is CourierAside.NextTry -> activity.getString(R.string.courier_aside_next_try, aside.seconds)
            }
        } else {
            ui.setLightPulsing(ivLight, false)
            ui.setDotsWorking(dots, false)
        }

        showNotice(noticeScan, look.scanNotice)
        showNotice(noticeState, look.stateNotice)

        if (look.batteryCard) {
            ui.bindExplainCard(
                cardBattery, activity.getString(R.string.courier_battery_title), activity.getString(R.string.courier_battery_body),
                activity.getString(R.string.courier_battery_allow), look.batteryButtons,
                onAllow = { askBattery() }, onNotNow = { answerBattery() },
            )
        } else {
            cardBattery.visibility = View.GONE
        }

        val asking = confirmReplace.state != ConfirmRowState.REST
        confirmReplaceHost.visibility = if (asking) View.VISIBLE else View.GONE

        btnPair.visibility = if (look.pairShown) View.VISIBLE else View.GONE
        tvPairHint.visibility = if (look.pairShown) View.VISIBLE else View.GONE
        btnPair.isEnabled = look.pairShown
        ui.setBusy(btnPair, look.pairBusy, activity.getString(R.string.courier_pair), activity.getString(R.string.courier_pair_busy))
        // setBusy gives a resting button back no icon: Pair keeps its link icon (the drawings) except while it spins.
        if (!look.pairBusy) btnPair.setIconResource(R.drawable.ic_link)

        switchCourier.isChecked = look.switchChecked
        switchCourier.isEnabled = look.switchEnabled
        tvLine.text = activity.getString(lineRes(look.switchLine))

        renderFacts(look.facts, models, now)

        keysSection.visibility = if (look.keysShown) View.VISIBLE else View.GONE
        val keys = summary
        tvSource.text = keys?.sourceId ?: DASH
        tvHostname.text = keys?.hostname ?: DASH
        tvFingerprint.text = keys?.let { CourierPairing.fingerprintLines(it.fingerprint).joinToString("\n") } ?: DASH
        val forgetAsking = confirmForget.state != ConfirmRowState.REST
        boxForget.visibility = if (forgetAsking) View.GONE else View.VISIBLE
        confirmForgetHost.visibility = if (forgetAsking) View.VISIBLE else View.GONE
    }

    private fun showNotice(view: View, notice: CourierNotice?) {
        if (notice == null) return host.ui.hideNotice(view)
        val words: CharSequence = if (notice.text == CourierNoticeText.COMPARE) compareWords() else activity.getString(noticeRes(notice.text))
        host.ui.showNotice(
            view, words,
            when (notice.kind) {
                CourierNoticeKind.BAD -> NoticeKind.BAD
                CourierNoticeKind.WARN -> NoticeKind.WARN
                CourierNoticeKind.INFO -> NoticeKind.INFO
            },
            notice.action?.let { activity.getString(actionRes(it)) },
        ) { notice.action?.let(::onAction) }
    }

    private fun onAction(action: CourierAction) = when (action) {
        CourierAction.TRY_NOW -> applyService()
        CourierAction.PAIR_AGAIN, CourierAction.SCAN_AGAIN, CourierAction.TRY_AGAIN -> startScan()
        CourierAction.FORGET_THESE_KEYS -> askForget()
    }

    /** "Compare before you answer." in bold, then the words with y and n in the mono face (edge.mjs YN). */
    private fun compareWords(): CharSequence {
        val lead = activity.getString(R.string.courier_notice_compare_lead)
        val yes = activity.getString(R.string.courier_answer_yes)
        val no = activity.getString(R.string.courier_answer_no)
        val rest = activity.getString(R.string.courier_notice_compare_rest, yes, no)
        val out = SpannableStringBuilder(lead).append(' ').append(rest)
        out.setSpan(StyleSpan(Typeface.BOLD), 0, lead.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        monoSpans(out, rest, lead.length + 1, listOf(" $yes " to yes, " $no " to no))
        return out
    }

    private fun monoSpans(out: SpannableStringBuilder, rest: String, offset: Int, marks: List<Pair<String, String>>) {
        val face = mono ?: return
        for ((context, word) in marks) {
            val at = rest.indexOf(context)
            if (at >= 0) out.setSpan(MonoSpan(face), offset + at + 1, offset + at + 1 + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun withMono(text: String, part: String): CharSequence {
        val out = SpannableStringBuilder(text)
        val face = mono ?: return out
        val at = text.indexOf(part)
        if (at >= 0) out.setSpan(MonoSpan(face), at, at + part.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return out
    }

    private fun renderFacts(list: List<CourierFact>, models: List<ModelEntry>, now: Long) {
        boxFacts.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        val ready = models.filter { it.state == EntryState.READY }
        val offered = CourierPagePolicy.offered(ready.count { it.kind == EntryKind.CHAT }, ready.count { it.kind == EntryKind.EMBEDDING })
        val rows = list.map { fact ->
            when (fact) {
                CourierFact.REQUESTS_SERVED ->
                    activity.getString(R.string.courier_fact_requests) to NumberFormat.getIntegerInstance(Locale.ENGLISH).format(CourierStatusStore.current.requestsServed)
                CourierFact.MODELS_OFFERED -> activity.getString(R.string.courier_fact_models) to offeredWords(offered)
                CourierFact.LAST_CONNECTED -> activity.getString(R.string.courier_fact_last_connected) to
                    CourierStatusStore.lastConnectedMs?.let { CourierClock.format(it, now, ZoneId.systemDefault()) }.orEmpty()
            }
        }
        if (rows == shownFacts) return
        shownFacts = rows
        facts.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        for ((label, value) in rows) {
            val row = inflater.inflate(R.layout.row_fact, facts, false)
            row.findViewById<TextView>(R.id.tv_fact_label).text = label
            row.findViewById<TextView>(R.id.tv_fact_value).text = value
            facts.addView(row)
            if (facts.childCount > 1) {
                (row.layoutParams as ViewGroup.MarginLayoutParams).topMargin = activity.resources.getDimensionPixelSize(ConsoleR.dimen.console_space_4)
            }
        }
    }

    private fun offeredWords(offered: CourierPagePolicy.Offered): String = when (offered.kinds) {
        CourierPagePolicy.OfferedKinds.NONE -> activity.getString(R.string.courier_models_none)
        else -> activity.getString(
            R.string.courier_models_offered, offered.count,
            activity.getString(
                when (offered.kinds) {
                    CourierPagePolicy.OfferedKinds.CHAT -> R.string.courier_kinds_chat
                    CourierPagePolicy.OfferedKinds.EMBEDDING -> R.string.courier_kinds_embedding
                    else -> R.string.courier_kinds_both
                },
            ),
        )
    }

    // ---------------------------------------------------------------- scanning and pairing

    private fun startScan() {
        if (scanning) return
        scanning = true
        refusal = null
        host.render()
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(activity, options).startScan()
            .addOnSuccessListener { barcode ->
                scanning = false
                onScanned(barcode.rawValue)
            }
            .addOnCanceledListener {
                scanning = false
                host.render()
            }
            .addOnFailureListener { e ->
                scanning = false
                val cancelled = e is MlKitException && e.errorCode == MlKitException.CODE_SCANNER_CANCELLED
                // A fixed class name only: the failure holds nothing of a code, but nothing about it is shown.
                if (!cancelled) Log.w(TAG, "The scanner could not open: ${e.javaClass.simpleName}")
                refusal = CourierPairing.refusalFor(cancelled)
                host.render()
            }
    }

    /** What the scanner read. The text lives in this call only: parsed, then dropped. */
    private fun onScanned(text: String?) {
        when (val decision = keeper.decide(text.orEmpty())) {
            is PairDecision.SaveNew -> save { keeper.saveNew(decision.bundle) }
            is PairDecision.AskReplace -> askReplace(decision.bundle)
            PairDecision.NotACourierCode -> refuse(ScanRefusal.NOT_A_COURIER_CODE)
            PairDecision.OtherSetup -> refuse(ScanRefusal.OTHER_SETUP)
        }
    }

    private fun refuse(why: ScanRefusal) {
        refusal = why
        host.render()
    }

    private fun save(write: () -> Unit) {
        try {
            write()
        } catch (e: IOException) {
            Log.e(TAG, "Could not save the Courier keys: ${e.javaClass.simpleName}")
            host.ui.brief(activity.getString(R.string.courier_brief_save_failed))
            return host.render()
        }
        refusal = null
        comparing = true
        pendingBundle = null
        refreshKeys()
    }

    private fun askReplace(bundle: SourceBundle) {
        pendingBundle = bundle
        confirmReplaceHost.visibility = View.VISIBLE
        confirmReplace.ask(
            host.ui, activity.getString(R.string.courier_replace_question), activity.getString(R.string.courier_replace_verb),
            activity.getString(R.string.courier_replace_busy),
            onVerb = {
                val next = pendingBundle
                pendingBundle = null
                if (next != null) save { keeper.replace(next) }
                confirmReplace.finish()
                host.render()
            },
            onKeep = {
                pendingBundle = null
                host.render()
            },
        )
        host.render()
    }

    // ---------------------------------------------------------------- the switch, Try now and the service

    private fun setCourier(on: Boolean) {
        CourierSetting.set(activity, on)
        applyService()
        host.render()
    }

    /** Asks the service to read the stored setting and the keys again: a plain in-app action with no extras (as ACTION_SET_NETWORK). */
    private fun applyService() {
        try {
            activity.startService(Intent(activity, InferenceService::class.java).apply { action = InferenceService.ACTION_APPLY_COURIER })
        } catch (e: IllegalStateException) {
            couldNotReachService(e)
        } catch (e: SecurityException) {
            couldNotReachService(e)
        }
    }

    private fun couldNotReachService(e: Exception) {
        Log.e(TAG, "Could not reach the inference service", e)
        host.ui.brief(activity.getString(R.string.courier_brief_unreachable))
    }

    // ---------------------------------------------------------------- forgetting

    private fun askForget() {
        confirmForgetHost.visibility = View.VISIBLE
        val command = activity.getString(R.string.courier_command_remove)
        confirmForget.ask(
            host.ui, withMono(activity.getString(R.string.courier_forget_question, command), command),
            activity.getString(R.string.courier_forget_verb), activity.getString(R.string.courier_forget_busy),
            onVerb = { forget() },
            onKeep = { host.render() },
        )
        host.render()
    }

    private fun forget() {
        activity.lifecycleScope.launch {
            val failed = try {
                withContext(Dispatchers.IO) { keeper.forget() }
                false
            } catch (e: IOException) {
                Log.e(TAG, "Could not delete the Courier keys: ${e.javaClass.simpleName}")
                true
            }
            confirmForget.finish()
            if (failed) {
                host.ui.brief(activity.getString(R.string.courier_brief_forget_failed))
            } else {
                summary = null
                comparing = false
                refusal = null
                host.ui.brief(activity.getString(R.string.courier_brief_forgotten), BriefKind.DONE)
            }
            host.render()
        }
    }

    // ---------------------------------------------------------------- the battery card

    // The exemption keeps the foreground service alive (docs/standards/android.md); it is asked for only from its card.
    @SuppressLint("BatteryLife")
    private fun askBattery() {
        awaitingBattery = true
        host.render()
        try {
            batteryLauncher.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${activity.packageName}".toUri()))
        } catch (e: android.content.ActivityNotFoundException) {
            Log.w(TAG, "No screen for the battery exemption", e)
            awaitingBattery = false
            answerBattery()
        }
    }

    /** Records an answer ("Not now", the system's answer or a failed launch): the card does not come back for it. */
    private fun answerBattery() {
        activity.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE).edit { putBoolean(KEY_ANSWERED_BATTERY, true) }
        host.render()
    }

    // ---------------------------------------------------------------- words

    private fun hasNetwork(): Boolean {
        val manager = activity.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun rowLineText(line: CourierRowLine, s: CourierPageState, now: Long): String = when (line) {
        CourierRowLine.NOT_PAIRED -> activity.getString(R.string.courier_row_not_paired)
        CourierRowLine.OFF -> activity.getString(R.string.courier_row_off)
        CourierRowLine.CONNECTING -> activity.getString(R.string.courier_row_connecting)
        CourierRowLine.CONNECTED ->
            activity.getString(R.string.courier_row_connected, s.status.sinceMs?.let { CourierClock.format(it, now, ZoneId.systemDefault()) }.orEmpty())
        CourierRowLine.WAITING_NO_NETWORK -> activity.getString(R.string.courier_row_waiting_no_network)
        CourierRowLine.WAITING -> activity.getString(R.string.courier_row_waiting)
        CourierRowLine.WAITING_FOR_SERVER -> activity.getString(R.string.courier_row_waiting_server)
        CourierRowLine.REMOVED -> activity.getString(R.string.courier_row_removed)
        CourierRowLine.REFUSED -> activity.getString(R.string.courier_row_refused)
    }

    private fun stateWordRes(state: CourierState) = when (state) {
        CourierState.OFF -> R.string.courier_state_off
        CourierState.CONNECTING -> R.string.courier_state_connecting
        CourierState.CONNECTED -> R.string.courier_state_connected
        CourierState.WAITING_TO_RETRY -> R.string.courier_state_waiting
        CourierState.WAITING_FOR_SERVER -> R.string.courier_state_waiting_server
        CourierState.REMOVED -> R.string.courier_state_removed
        CourierState.REFUSED -> R.string.courier_state_refused
    }

    private fun lineRes(line: CourierLine) = when (line) {
        CourierLine.SWITCH_OFFLINE -> R.string.courier_line_offline
        CourierLine.SWITCH_CONNECTING -> R.string.courier_line_connecting
        CourierLine.SWITCH_ONLINE -> R.string.courier_line_online
        CourierLine.SWITCH_WAITING_SERVER -> R.string.courier_line_waiting_server
        CourierLine.SWITCH_PAIR_FIRST -> R.string.courier_line_pair_first
        CourierLine.SWITCH_START_SERVER -> R.string.courier_line_start_server
        CourierLine.SWITCH_ADD_MODEL -> R.string.courier_line_add_model
        CourierLine.SWITCH_WAIT_MODEL -> R.string.courier_line_wait_model
        CourierLine.SWITCH_REMOVED -> R.string.courier_line_removed
        CourierLine.SWITCH_REFUSED -> R.string.courier_line_refused
        CourierLine.SWITCH_KEYS_UNREADABLE -> R.string.courier_line_keys_unreadable
    }

    private fun noticeRes(text: CourierNoticeText) = when (text) {
        CourierNoticeText.NO_NETWORK -> R.string.courier_notice_no_network
        CourierNoticeText.UNREACHABLE -> R.string.courier_notice_unreachable
        CourierNoticeText.REMOVED -> R.string.courier_notice_removed
        CourierNoticeText.REFUSED -> R.string.courier_notice_refused
        CourierNoticeText.KEYS_UNREADABLE -> R.string.courier_notice_keys_unreadable
        CourierNoticeText.NOT_A_COURIER_CODE -> R.string.courier_notice_not_a_code
        CourierNoticeText.SCANNER_UNAVAILABLE -> R.string.courier_notice_no_scanner
        CourierNoticeText.OTHER_SETUP -> R.string.courier_notice_other_setup
        CourierNoticeText.COMPARE -> R.string.courier_notice_compare_lead
    }

    private fun actionRes(action: CourierAction) = when (action) {
        CourierAction.TRY_NOW -> R.string.courier_action_try_now
        CourierAction.PAIR_AGAIN -> R.string.courier_action_pair_again
        CourierAction.SCAN_AGAIN -> R.string.courier_action_scan_again
        CourierAction.TRY_AGAIN -> R.string.try_again
        CourierAction.FORGET_THESE_KEYS -> R.string.courier_action_forget_these
    }

    /** The mono face over a span of words (the command, y and n), as the drawings set them. */
    private class MonoSpan(private val face: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) {
            paint.typeface = face
        }

        override fun updateMeasureState(paint: TextPaint) {
            paint.typeface = face
        }
    }

    private companion object {
        const val TAG = "CourierPage"
        const val KEY_ANSWERED_BATTERY = "explain_courier_battery_answered"
        const val DASH = "—"
        const val DEBUG_SCAN_FILE = "courier-scan.txt"
        const val TICK_MS = 1000L
    }
}
