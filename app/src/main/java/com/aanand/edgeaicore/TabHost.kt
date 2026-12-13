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

    /** Shows the page of the model [id] under the Models tab, with Back to the list: the one way in (the Models rows, and the Server tab's model rows). */
    fun openModel(id: String)

    /** Shows the Models tab. */
    fun openModels()

    /** Shows Courier's page under the Server tab, with Back to Server. */
    fun openCourier()

    /** A model was added to the list (the Server tab's failure may be fixed by it). */
    fun modelAdded()

    /** Sends a ripple through the sphere. */
    fun ripple()

    /** Shows why a control is switched off, or hides [view] when [reason] is null. */
    fun showReason(view: TextView, reason: OffReason?)
}
