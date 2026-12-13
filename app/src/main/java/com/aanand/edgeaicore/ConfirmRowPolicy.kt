package com.aanand.edgeaicore

/** Where a confirm row is (rule book 7.8, "Asking first, in place"): resting (the screen's own row shows), asking, or running the action. */
enum class ConfirmRowState { REST, ASKING, BUSY }

/** What the open confirm row shows and lets the person do. */
data class ConfirmRowLook(
    /** The row is the question (otherwise it is not shown: the screen's own row is). */
    val visible: Boolean,
    /** The red verb has its own (red) look: true while asking and while it is busy, which keeps its own look (7.1); it cannot be pressed while busy. */
    val verbEnabled: Boolean,
    /** Keep can be pressed; switched off it takes the off look (7.1). */
    val keepEnabled: Boolean,
    /** The red verb shows its spinner and busy words. */
    val verbBusy: Boolean,
    /** Focus lands on Keep when the row opens, so Enter never removes by accident. */
    val focusOnKeep: Boolean,
    /** Back keeps (and, while the action runs, does nothing). */
    val backKeeps: Boolean,
)

/**
 * The states of the confirm row, `Widget.Console.ConfirmRow` (rule book 7.8): the bin turns the row into the question, a red
 * verb and an Outline Keep of equal width. Keep, Back and the next row's question all return it to resting; the red verb runs
 * the action, and while it runs both buttons are off and Back changes nothing. Plain Kotlin.
 */
object ConfirmRowPolicy {
    fun look(state: ConfirmRowState): ConfirmRowLook = when (state) {
        ConfirmRowState.REST -> ConfirmRowLook(visible = false, verbEnabled = false, keepEnabled = false, verbBusy = false, focusOnKeep = false, backKeeps = false)
        ConfirmRowState.ASKING -> ConfirmRowLook(visible = true, verbEnabled = true, keepEnabled = true, verbBusy = false, focusOnKeep = true, backKeeps = true)
        ConfirmRowState.BUSY -> ConfirmRowLook(visible = true, verbEnabled = true, keepEnabled = false, verbBusy = true, focusOnKeep = false, backKeeps = false)
    }

    /** The bin was pressed. A row that is already asking, or running its action, stays as it is. */
    fun ask(state: ConfirmRowState): ConfirmRowState = if (state == ConfirmRowState.REST) ConfirmRowState.ASKING else state

    /** Keep or Back: an asking row goes back to resting; a running one cannot be kept. */
    fun keep(state: ConfirmRowState): ConfirmRowState = if (state == ConfirmRowState.ASKING) ConfirmRowState.REST else state

    /** The red verb was pressed: an asking row runs its action. */
    fun confirm(state: ConfirmRowState): ConfirmRowState = if (state == ConfirmRowState.ASKING) ConfirmRowState.BUSY else state

    /** The action ended (done or failed): the row is resting again. */
    fun finish(state: ConfirmRowState): ConfirmRowState = if (state == ConfirmRowState.BUSY) ConfirmRowState.REST else state
}

/**
 * "Only one row asks at a time" (7.8): the rows of one list share a group. When a row asks, the one that was asking is
 * displaced and goes back to resting. A row running its action is never displaced. Plain Kotlin.
 */
class ConfirmRowGroup<T : Any>(private val keep: (T) -> Unit) {
    private var asking: T? = null

    /** The row now asking, if any. */
    val current: T? get() = asking

    /** [row] asks: the row that was asking (another one) is kept. */
    fun ask(row: T) {
        val before = asking
        asking = row
        if (before != null && before != row) keep(before)
    }

    /** [row] stopped asking (kept, or ran its action). */
    fun release(row: T) {
        if (asking == row) asking = null
    }
}
