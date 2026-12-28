package com.aanand.edgeaicore

/**
 * What the service does when the link reports a change ([CourierLink]'s `onStatus`), apart from the Android calls so a test can
 * drive it. It runs on the library's thread, so each reaction only posts.
 *
 * [announce] tells the UI (every change, counters included). [recheck] asks the service to apply the policy again: only when a
 * final state is newly reached (the reason changed), so the link stops promptly and an unchanged final state cannot start a loop.
 * [refreshNotification] follows the reason, never the counters.
 */
class CourierStatusReactions(
    private val announce: () -> Unit,
    private val recheck: () -> Unit,
    private val refreshNotification: () -> Unit,
) {
    fun onStatus(before: CourierReason, now: CourierStatusSnapshot) {
        announce()
        if (before == now.reason) return
        if (now.reason.isFinal) recheck()
        refreshNotification()
    }
}
