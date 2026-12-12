package com.aanand.edgeaicore

import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * What a tab class may use from the activity that holds it ([MainActivity]). A tab never computes [Controls]: it asks
 * for [render], and the activity computes them once and hands each tab its part. Main thread unless a member says so.
 */
interface TabHost {
    /** The activity, for resources, preferences, services, the window and [AppCompatActivity.runOnUiThread]. */
    val activity: AppCompatActivity

    /** The pieces shown from code (brief message, confirming sheet, explain card, busy spinner). */
    val ui: ConsoleUi

    /** Recomputes every control's state and hands it to each tab. */
    fun render()

    /** Marks [task] busy and redraws. Main thread. */
    fun startBusy(task: BusyTask)

    /** Ends [task] from any thread (called from `finally` blocks). */
    fun endBusy(task: BusyTask)

    /** Adds a line (or, with [newLine] false, text on the last line) to the user-visible diagnostics log. */
    fun appendLog(msg: String, newLine: Boolean = true)

    /** Shows the Backend settings page of the model [id] (until each model has its own page, AEAC-63). */
    fun openModel(id: String)

    /** Shows the Models tab. */
    fun openModels()

    /** A model was added to the list (the Server tab's failure may be fixed by it). */
    fun modelAdded()

    /** Sends a ripple through the sphere. */
    fun ripple()

    /** Shows why a control is switched off, or hides [view] when [reason] is null. */
    fun showReason(view: TextView, reason: OffReason?)
}
