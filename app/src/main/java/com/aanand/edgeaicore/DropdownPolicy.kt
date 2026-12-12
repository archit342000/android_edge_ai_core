package com.aanand.edgeaicore

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/**
 * The state an option ends in (rule book 7.2: "a model that is loaded, loading or not loaded"), shown as a status light and its
 * word. [level] is the light's level in `drawable/status_light.xml` (0 off, 1 starting, 2 ready, 3 error).
 */
enum class OptionState(val level: Int, @StringRes val word: Int) {
    READY(2, R.string.pick_state_ready),
    LOADING(1, R.string.pick_state_loading),
    NOT_LOADED(0, R.string.pick_state_not_loaded),
}

/**
 * One option of a drop-down (7.2): its [title], a muted [detail] line (kind and size, say), the short muted [short] word the box
 * shows after the chosen one, an [icon] for the box, and its [state] (null: nothing is known, so the option has one line and no light).
 * [id] is what the screen knows it by.
 */
data class DropdownOption(
    val id: String,
    val title: String,
    val detail: String? = null,
    val short: String? = null,
    @DrawableRes val icon: Int = 0,
    val state: OptionState? = null,
)

/** The drop-down's option model: which option is chosen, the words an option says, and what choosing does. Plain Kotlin. */
object DropdownPolicy {
    /** The chosen option, or null when [chosenId] is none of [options]. */
    fun chosen(options: List<DropdownOption>, chosenId: String?): DropdownOption? = options.firstOrNull { it.id == chosenId }

    /** Whether [option] is the chosen one (the tint, the tick and the blue title). */
    fun isChosen(option: DropdownOption, chosenId: String?): Boolean = option.id == chosenId

    /** The option a press on [pickedId] chooses: that one if it is listed, otherwise the choice stays as it was. */
    fun choose(options: List<DropdownOption>, current: String?, pickedId: String): String? =
        if (options.any { it.id == pickedId }) pickedId else current

    /** The word of an option's state, or null when it has none. */
    @StringRes
    fun stateWord(option: DropdownOption): Int? = option.state?.word

    /** The light level of an option's state, or null when it has none. */
    fun stateLevel(option: DropdownOption): Int? = option.state?.level

    /** What an option says to TalkBack: title, detail, state word and, if chosen, [selectedWord], each only when there is one. */
    fun spoken(option: DropdownOption, stateWord: String?, chosen: Boolean, selectedWord: String): String =
        listOfNotNull(option.title, option.detail, stateWord, selectedWord.takeIf { chosen }).filter { it.isNotBlank() }.joinToString(", ")

    /** What the closed box says to TalkBack: the field's [label], the chosen option's title and short word. */
    fun boxSpoken(label: String, option: DropdownOption?): String =
        listOfNotNull(label, option?.title, option?.short).filter { it.isNotBlank() }.joinToString(", ")
}
