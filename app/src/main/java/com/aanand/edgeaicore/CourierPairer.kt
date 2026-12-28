package com.aanand.edgeaicore

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.StringRes
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.architanand.courier.SourceBundle
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** What is being done off the main thread for the Courier page. */
enum class CourierWork { REPLACING, FORGETTING }

/** A brief message the page shows once, from work that ended off the main thread. */
class CourierBrief(@StringRes val words: Int, val done: Boolean = false)

/**
 * What belongs to one visit to the Courier page and must outlive the activity that shows it (a turn, or the system taking the
 * activity while Google's scanner is up): the scanner's outcome, the comparison reminder, a re-enrolment waiting for its answer.
 * Process-wide and in memory only; never saved instance state. A bundle held here is parsed (it holds secrets, shows none); the
 * scanned text is never held. The page listens (weakly) and redraws on the main thread. [leave] clears the visit.
 */
object CourierVisit {
    @Volatile var scanning = false
    @Volatile var refusal: ScanRefusal? = null
    @Volatile var comparing = false
    @Volatile var pendingBundle: SourceBundle? = null
    @Volatile var working: CourierWork? = null
    @Volatile private var brief: CourierBrief? = null
    private var listener: WeakReference<Runnable>? = null

    @Synchronized
    fun listen(onChange: Runnable?) {
        listener = onChange?.let { WeakReference(it) }
    }

    fun changed() {
        synchronized(this) { listener?.get() }?.run()
    }

    fun tell(brief: CourierBrief) {
        this.brief = brief
        changed()
    }

    /** The brief message waiting to be shown, once. */
    @Synchronized
    fun takeBrief(): CourierBrief? = brief.also { brief = null }

    fun leave() {
        // a scanner that never reports back (its screen was killed) must not leave Pair busy for the rest of the process
        scanning = false
        refusal = null
        comparing = false
        pendingBundle = null
    }
}

/** Asks the service to read the stored Courier setting and keys again: the plain in-app action with no extras. False if it could not be reached. */
fun applyCourierService(context: Context): Boolean = try {
    context.startService(Intent(context, InferenceService::class.java).apply { action = InferenceService.ACTION_APPLY_COURIER })
    true
} catch (e: IllegalStateException) {
    Log.e("CourierPairer", "Could not reach the inference service", e)
    false
} catch (e: SecurityException) {
    Log.e("CourierPairer", "Could not reach the inference service", e)
    false
}

/**
 * Runs the scanner and every Keystore or file step of pairing off the main thread, on the application context, so nothing holds
 * the activity. It reports into [CourierVisit]. The scanned text is a parameter of [onScanned] only.
 */
class CourierPairer private constructor(context: Context) {
    private val app = context.applicationContext
    private val io: Executor = Executors.newSingleThreadExecutor { Thread(it, "courier-pairing") }
    private val keeper = CourierKeeper(
        store = AndroidCourierKeys.store(app),
        setSetting = { CourierSetting.set(app, it) },
        clearHold = { CourierSetting.clearHold(app) },
        resetStatus = { CourierStatusStore.publish(CourierStatusSnapshot.OFF) },
        ensureToken = { TokenManager.getInstance(app).ensureToken() },
        applyLink = { applyCourierService(app) },
    )

    /** The saved keys, opened (off the main thread). */
    fun stored(): StoredKeys = keeper.stored()

    /**
     * Opens Google's scanner. [launcher] is the activity the person pressed Pair in: the scanner's client is made from it for this
     * call (the scanner starts its own screen from a context it can start an activity from) and nothing here keeps it.
     */
    fun scan(launcher: Context) {
        if (CourierVisit.scanning) return
        CourierVisit.scanning = true
        CourierVisit.refusal = null
        CourierVisit.changed()
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(launcher, options).startScan()
            .addOnSuccessListener { barcode ->
                CourierVisit.scanning = false
                onScanned(barcode.rawValue)
            }
            .addOnCanceledListener {
                CourierVisit.scanning = false
                CourierVisit.changed()
            }
            .addOnFailureListener { e ->
                CourierVisit.scanning = false
                val cancelled = e is MlKitException && e.errorCode == MlKitException.CODE_SCANNER_CANCELLED
                // A fixed class name only: the failure holds nothing of a code, but nothing about it is shown.
                if (!cancelled) Log.w(TAG, "The scanner could not open: ${e.javaClass.simpleName}")
                CourierVisit.refusal = CourierPairing.refusalFor(cancelled)
                CourierVisit.changed()
            }
    }

    /** What the scanner read. The text lives in this call and the task it starts: parsed, then dropped. */
    fun onScanned(text: String?) {
        val read = text.orEmpty()
        io.execute {
            when (val decision = keeper.decide(read)) {
                is PairDecision.SaveNew -> saveNew(decision.bundle)
                is PairDecision.AskReplace -> {
                    CourierVisit.pendingBundle = decision.bundle
                    CourierVisit.changed()
                }
                PairDecision.NotACourierCode -> refuse(ScanRefusal.NOT_A_COURIER_CODE)
                PairDecision.OtherSetup -> refuse(ScanRefusal.OTHER_SETUP)
            }
        }
    }

    private fun refuse(why: ScanRefusal) {
        CourierVisit.refusal = why
        CourierVisit.changed()
    }

    private fun saveNew(bundle: SourceBundle) {
        try {
            keeper.saveNew(bundle)
        } catch (e: IOException) {
            return failedSave(e)
        }
        saved()
    }

    /** The question was answered Replace. */
    fun replace() {
        // the question was answered after the page was left: nothing is pending, nothing is replaced
        val bundle = CourierVisit.pendingBundle ?: return
        CourierVisit.working = CourierWork.REPLACING
        io.execute {
            try {
                keeper.replace(bundle)
            } catch (e: IOException) {
                CourierVisit.pendingBundle = null
                CourierVisit.working = null
                return@execute failedSave(e)
            }
            CourierVisit.pendingBundle = null
            CourierVisit.working = null
            saved()
        }
    }

    /** The question was answered Keep (or the page was left). */
    fun keep() {
        CourierVisit.pendingBundle = null
    }

    private fun saved() {
        CourierVisit.refusal = null
        CourierVisit.comparing = true
        CourierVisit.changed()
    }

    private fun failedSave(e: IOException) {
        Log.e(TAG, "Could not save the Courier keys: ${e.javaClass.simpleName}")
        CourierVisit.tell(CourierBrief(R.string.courier_brief_save_failed))
    }

    /** Stops the link, deletes the keys, and says honestly what happened. */
    fun forget() {
        CourierVisit.working = CourierWork.FORGETTING
        io.execute {
            val brief = try {
                if (keeper.forget()) CourierBrief(R.string.courier_brief_forgotten, done = true) else CourierBrief(R.string.courier_brief_forgotten_not_told)
            } catch (e: IOException) {
                Log.e(TAG, "Could not delete the Courier keys: ${e.javaClass.simpleName}")
                CourierBrief(R.string.courier_brief_forget_failed)
            }
            CourierVisit.comparing = false
            CourierVisit.refusal = null
            CourierVisit.working = null
            CourierVisit.tell(brief)
        }
    }

    /** Debug builds only (the caller checks): the text of a code in a file, handled as if the scanner had read it. */
    fun debugScan(file: File) {
        io.execute {
            val text = file.readText()
            file.delete()
            onScanned(text)
        }
    }

    companion object {
        private const val TAG = "CourierPairer"

        // It holds only the application context, which lives as long as the process: no activity is kept.
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance: CourierPairer? = null

        fun of(context: Context): CourierPairer =
            instance ?: synchronized(this) { instance ?: CourierPairer(context).also { instance = it } }
    }
}
