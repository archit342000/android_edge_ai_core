package com.aanand.edgeaicore

/** What the service does with the listener when the person's network setting and the running listener may differ. */
enum class BindAction { NONE, START, RESTART }

object ServerBindPolicy {
    /** [bound] is the mode of the running listener (null when there is none); [wanted] is the stored setting. */
    fun next(bound: Boolean?, wanted: Boolean): BindAction = when {
        bound == null -> BindAction.START
        bound == wanted -> BindAction.NONE
        else -> BindAction.RESTART
    }
}
