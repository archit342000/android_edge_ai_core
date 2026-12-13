package com.aanand.edgeaicore

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import dev.architanand.console.views.R as ConsoleR

/**
 * The kinds of notice strip (rule book 7.11, the library's `ui-notice`): the colour of its light and its background. Only a bad
 * notice colours its edge (red at 45%); a warn notice keeps the panel edge. An info notice (the light's own colour, no tone) is the
 * library's plain `ui-notice`, as the Courier page's comparison reminder is drawn. `ConsoleUi.showNotice` applies them.
 */
enum class NoticeKind(@ColorRes val light: Int, @DrawableRes val background: Int) {
    BAD(ConsoleR.color.console_bad, R.drawable.notice_background_bad),
    WARN(ConsoleR.color.console_warn, R.drawable.notice_background),
    INFO(ConsoleR.color.console_led, R.drawable.notice_background),
}

/**
 * The kinds of brief message (rule book 7.11, the library's `Toast`): the mark before the words and its colour. DONE is something
 * that just happened as asked (the tick in green); INFO is everything else (the info mark in the lit blue). `ConsoleUi.brief` applies them.
 */
enum class BriefKind(@DrawableRes val icon: Int, @ColorRes val iconColour: Int) {
    DONE(R.drawable.ic_check, ConsoleR.color.console_ok),
    INFO(R.drawable.ic_info, ConsoleR.color.console_led),
}
