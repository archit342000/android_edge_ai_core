package com.aanand.edgeaicore

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A scanned code the page refused, with what the person is told (drawings courier-badcode, courier-noplay, courier-otherroot). */
enum class ScanRefusal { NOT_A_COURIER_CODE, SCANNER_UNAVAILABLE, OTHER_SETUP }

/** The state the page's state line names. */
/** [KEYS_UNREADABLE] is the held state of keys that cannot be opened: the gateway refused nothing, so it has its own word. */
enum class CourierState { OFF, CONNECTING, CONNECTED, WAITING_TO_RETRY, WAITING_FOR_SERVER, REMOVED, REFUSED, KEYS_UNREADABLE }

/**
 * The status light beside the state word (7.11). [WORKING] is the pulsing blue light with the three working dots (7.12).
 * [level] is the light's level in `drawable/status_light.xml`.
 */
enum class CourierLight(val level: Int) { OFF(0), WORKING(1), OK(2), BAD(3), WARN(4) }

/** The words at the end of the state line. */
sealed interface CourierAside {
    data object None : CourierAside
    data class Since(val atMs: Long) : CourierAside
    data class NextTry(val seconds: Long) : CourierAside
}

/** Every line of words the page and its row can show: the policy picks one, the screen maps it to its string resource. */
enum class CourierLine {
    // the switch's second line
    SWITCH_OFFLINE, SWITCH_CONNECTING, SWITCH_ONLINE, SWITCH_WAITING_SERVER,
    SWITCH_PAIR_FIRST, SWITCH_START_SERVER, SWITCH_ADD_MODEL, SWITCH_WAIT_MODEL,
    SWITCH_REMOVED, SWITCH_REFUSED, SWITCH_KEYS_UNREADABLE,
}

/** What each notice says. */
enum class CourierNoticeText {
    NO_TOKEN, NO_NETWORK, UNREACHABLE, REMOVED, REFUSED, KEYS_UNREADABLE,
    NOT_A_COURIER_CODE, SCANNER_UNAVAILABLE, OTHER_SETUP, COMPARE,
}

/** The one action a notice carries. */
enum class CourierAction { TRY_NOW, PAIR_AGAIN, SCAN_AGAIN, TRY_AGAIN, FORGET_THESE_KEYS }

/** The look of a notice: [BAD] red (what failed), [WARN] amber (it waits), [INFO] the plain blue light (a reminder). */
enum class CourierNoticeKind { BAD, WARN, INFO }

data class CourierNotice(val text: CourierNoticeText, val kind: CourierNoticeKind, val action: CourierAction?)

/** One fact of the state's box: its label and its value, which is a count, a time or words the screen builds. */
enum class CourierFact { REQUESTS_SERVED, MODELS_OFFERED, LAST_CONNECTED }

/** The second line of the Courier row in the Server tab's box. */
enum class CourierRowLine { NOT_PAIRED, OFF, CONNECTING, CONNECTED, WAITING_NO_NETWORK, WAITING, WAITING_FOR_SERVER, REMOVED, REFUSED, KEYS_UNREADABLE }

/** Everything the page's look depends on. Plain values only: the screen reads them from the stores, the system and the registry. */
data class CourierPageState(
    /** A key record exists (a cheap check, [CourierSourceFactory.hasKeys]). */
    val paired: Boolean,
    /** The stored [CourierSetting]. */
    val setting: Boolean,
    val status: CourierStatusSnapshot,
    /** The server status as the Server tab shows it. */
    val server: ServerStatus,
    /** Any model is added on the Models tab. */
    val modelAdded: Boolean,
    /** An access token exists; without one the server refuses every request that arrives over the link. */
    val hasToken: Boolean = true,
    /** The device has a network to connect over (told apart only to word the Waiting notice). */
    val hasNetwork: Boolean = true,
    val batteryMissing: Boolean = false,
    val batteryAnswered: Boolean = false,
    /** The battery card's request is waiting for its result: its buttons are switched off. */
    val batteryAwaiting: Boolean = false,
    /** The scanner is being opened: Pair is busy. */
    val scanning: Boolean = false,
    /** A scanned code was refused; shown until the person scans again or leaves the page. */
    val refusal: ScanRefusal? = null,
    /** Keys were saved on this visit and the laptop is waiting for the comparison (drawing courier-compare). */
    val comparing: Boolean = false,
    val nowMs: Long = 0,
    val lastConnectedMs: Long? = null,
)

/** What the page shows. A null part is not shown. */
data class CourierPageLook(
    val paired: Boolean,
    /** The state line (paired pages, except while the fingerprint is being compared). */
    val state: CourierState?,
    val light: CourierLight,
    val aside: CourierAside,
    /** The notice the state needs. */
    val stateNotice: CourierNotice?,
    /** The notice for a refused scan, or the comparison reminder. */
    val scanNotice: CourierNotice?,
    val batteryCard: Boolean,
    val batteryButtons: Boolean,
    val switchChecked: Boolean,
    val switchEnabled: Boolean,
    val switchLine: CourierLine,
    val facts: List<CourierFact>,
    /** Pair with a QR code: the page's one Main button, only while not paired. */
    val pairShown: Boolean,
    val pairBusy: Boolean,
    /** Keys on this phone and the Forget row. */
    val keysShown: Boolean,
    val rowLine: CourierRowLine,
)

/**
 * What the Courier page shows for each state (drawings courier-notpaired to courier-forgotten). Plain Kotlin: no Android calls.
 *
 * A removed or refused phone (the held final state, [CourierSetting.hold], read through [CourierStatusStore.shown]) has the setting
 * really off, as the service switched it off; its switch is disabled with the reason. Pairing again, replacing the keys and
 * forgetting them end the hold, and none of them turns Courier on: the person does that with the switch.
 */
object CourierPagePolicy {
    private val ON_STATES = setOf(CourierState.CONNECTING, CourierState.CONNECTED, CourierState.WAITING_TO_RETRY, CourierState.WAITING_FOR_SERVER)

    /**
     * Whether the comparison reminder (courier-compare) is still due: it stays until the page is left or the keys are forgotten, and
     * ends at the first Connected, which proves the laptop answered y. Switching on and Try now do not end it.
     */
    fun reminderStillDue(comparing: Boolean, state: CourierState): Boolean = comparing && state != CourierState.CONNECTED

    /** The state the person sees for a paired phone. */
    fun stateOf(s: CourierPageState): CourierState {
        val reason = s.status.reason
        return when {
            // a held final state beats the switch, which the service has switched off
            reason == CourierReason.REMOVED -> CourierState.REMOVED
            reason == CourierReason.REFUSED && s.status.code == CourierStatusSnapshot.CODE_KEYS_UNREADABLE -> CourierState.KEYS_UNREADABLE
            reason == CourierReason.REFUSED -> CourierState.REFUSED
            !s.setting -> CourierState.OFF
            reason == CourierReason.CONNECTING -> CourierState.CONNECTING
            reason == CourierReason.CONNECTED -> CourierState.CONNECTED
            reason == CourierReason.WAITING_TO_RETRY -> CourierState.WAITING_TO_RETRY
            // on and paired, the link not up: waiting for the server (the service may not have said so yet)
            else -> CourierState.WAITING_FOR_SERVER
        }
    }

    /** Why the switch cannot be turned on, or null when it can: a running server with a model ready. */
    private fun cannotSwitchOn(s: CourierPageState): CourierLine? = when {
        !s.modelAdded -> CourierLine.SWITCH_ADD_MODEL
        s.server == ServerStatus.READY -> null
        s.server == ServerStatus.STARTING -> CourierLine.SWITCH_WAIT_MODEL
        else -> CourierLine.SWITCH_START_SERVER
    }

    fun look(s: CourierPageState): CourierPageLook {
        if (!s.paired) return unpaired(s)
        val state = stateOf(s)
        val final = state == CourierState.REMOVED || state == CourierState.REFUSED || state == CourierState.KEYS_UNREADABLE
        val keysUnreadable = s.status.code == CourierStatusSnapshot.CODE_KEYS_UNREADABLE
        val off = cannotSwitchOn(s)
        val switchLine = when (state) {
            CourierState.OFF -> off ?: CourierLine.SWITCH_OFFLINE
            CourierState.CONNECTING -> CourierLine.SWITCH_CONNECTING
            CourierState.CONNECTED, CourierState.WAITING_TO_RETRY -> CourierLine.SWITCH_ONLINE
            CourierState.WAITING_FOR_SERVER -> CourierLine.SWITCH_WAITING_SERVER
            CourierState.REMOVED -> CourierLine.SWITCH_REMOVED
            CourierState.REFUSED -> CourierLine.SWITCH_REFUSED
            CourierState.KEYS_UNREADABLE -> CourierLine.SWITCH_KEYS_UNREADABLE
        }
        val noToken = state in ON_STATES && !s.hasToken
        val notice = when (state) {
            CourierState.WAITING_TO_RETRY ->
                CourierNotice(if (s.hasNetwork) CourierNoticeText.UNREACHABLE else CourierNoticeText.NO_NETWORK, CourierNoticeKind.WARN, CourierAction.TRY_NOW)
            CourierState.REMOVED -> CourierNotice(CourierNoticeText.REMOVED, CourierNoticeKind.BAD, CourierAction.PAIR_AGAIN)
            CourierState.REFUSED -> CourierNotice(CourierNoticeText.REFUSED, CourierNoticeKind.BAD, CourierAction.PAIR_AGAIN)
            CourierState.KEYS_UNREADABLE -> CourierNotice(CourierNoticeText.KEYS_UNREADABLE, CourierNoticeKind.BAD, CourierAction.PAIR_AGAIN)
            else -> if (noToken) CourierNotice(CourierNoticeText.NO_TOKEN, CourierNoticeKind.BAD, action = null) else null
        }
        val scanNotice = when {
            s.refusal != null -> refusalNotice(s.refusal)
            s.comparing -> CourierNotice(CourierNoticeText.COMPARE, CourierNoticeKind.INFO, CourierAction.FORGET_THESE_KEYS)
            else -> null
        }
        return CourierPageLook(
            paired = true,
            // the state line waits only for the comparison of keys that are still Off (courier-compare); any other state shows it
            state = if (s.comparing && state == CourierState.OFF) null else state,
            light = when (state) {
                CourierState.OFF -> CourierLight.OFF
                CourierState.CONNECTING -> CourierLight.WORKING
                // connected, yet every request fails: not the green light
                CourierState.CONNECTED -> if (noToken) CourierLight.BAD else CourierLight.OK
                CourierState.WAITING_TO_RETRY, CourierState.WAITING_FOR_SERVER -> CourierLight.WARN
                CourierState.REMOVED, CourierState.REFUSED, CourierState.KEYS_UNREADABLE -> CourierLight.BAD
            },
            aside = when (state) {
                CourierState.CONNECTED -> s.status.sinceMs?.let { CourierAside.Since(it) } ?: CourierAside.None
                CourierState.WAITING_TO_RETRY -> s.status.retryAtMs?.let { CourierAside.NextTry(secondsUntil(it, s.nowMs)) } ?: CourierAside.None
                else -> CourierAside.None
            },
            stateNotice = notice,
            scanNotice = scanNotice,
            batteryCard = state in ON_STATES && s.batteryMissing && !s.batteryAnswered,
            batteryButtons = !s.batteryAwaiting,
            switchChecked = state in ON_STATES,
            switchEnabled = when (state) {
                CourierState.OFF -> off == null
                CourierState.REMOVED, CourierState.REFUSED, CourierState.KEYS_UNREADABLE -> false
                else -> true
            },
            switchLine = switchLine,
            facts = when (state) {
                CourierState.CONNECTED -> listOf(CourierFact.REQUESTS_SERVED, CourierFact.MODELS_OFFERED)
                CourierState.WAITING_TO_RETRY ->
                    (if (s.lastConnectedMs != null) listOf(CourierFact.LAST_CONNECTED) else emptyList()) + CourierFact.REQUESTS_SERVED
                else -> emptyList()
            },
            pairShown = false,
            pairBusy = false,
            keysShown = true,
            rowLine = rowLine(state, s),
        )
    }

    private fun unpaired(s: CourierPageState) = CourierPageLook(
        paired = false,
        state = null,
        light = CourierLight.OFF,
        aside = CourierAside.None,
        stateNotice = null,
        scanNotice = s.refusal?.let { refusalNotice(it) },
        batteryCard = false,
        batteryButtons = false,
        switchChecked = false,
        switchEnabled = false,
        switchLine = CourierLine.SWITCH_PAIR_FIRST,
        facts = emptyList(),
        pairShown = true,
        pairBusy = s.scanning,
        keysShown = false,
        rowLine = CourierRowLine.NOT_PAIRED,
    )

    private fun refusalNotice(refusal: ScanRefusal) = when (refusal) {
        ScanRefusal.NOT_A_COURIER_CODE -> CourierNotice(CourierNoticeText.NOT_A_COURIER_CODE, CourierNoticeKind.BAD, CourierAction.SCAN_AGAIN)
        ScanRefusal.SCANNER_UNAVAILABLE -> CourierNotice(CourierNoticeText.SCANNER_UNAVAILABLE, CourierNoticeKind.BAD, CourierAction.TRY_AGAIN)
        // no action: the way out is the Forget row on the same page
        ScanRefusal.OTHER_SETUP -> CourierNotice(CourierNoticeText.OTHER_SETUP, CourierNoticeKind.BAD, action = null)
    }

    private fun rowLine(state: CourierState, s: CourierPageState) = when (state) {
        CourierState.OFF -> CourierRowLine.OFF
        CourierState.CONNECTING -> CourierRowLine.CONNECTING
        CourierState.CONNECTED -> CourierRowLine.CONNECTED
        CourierState.WAITING_TO_RETRY -> if (s.hasNetwork) CourierRowLine.WAITING else CourierRowLine.WAITING_NO_NETWORK
        CourierState.WAITING_FOR_SERVER -> CourierRowLine.WAITING_FOR_SERVER
        CourierState.REMOVED -> CourierRowLine.REMOVED
        CourierState.REFUSED -> CourierRowLine.REFUSED
        CourierState.KEYS_UNREADABLE -> CourierRowLine.KEYS_UNREADABLE
    }

    /** The row's second line for the Server tab's box; the same decision as the page's state. */
    fun rowLine(s: CourierPageState): CourierRowLine = if (!s.paired) CourierRowLine.NOT_PAIRED else rowLine(stateOf(s), s)

    /** Whole seconds to [retryAtMs], never below 1 (the next try is "in 1 s", not "in 0 s"). */
    fun secondsUntil(retryAtMs: Long, nowMs: Long): Long = maxOf(1L, (retryAtMs - nowMs + 999) / 1000)

    /** "2, chat and embedding": the models that are ready, counted, and the kinds among them. */
    fun offered(chat: Int, embedding: Int): Offered = Offered(
        chat + embedding,
        when {
            chat > 0 && embedding > 0 -> OfferedKinds.CHAT_AND_EMBEDDING
            chat > 0 -> OfferedKinds.CHAT
            embedding > 0 -> OfferedKinds.EMBEDDING
            else -> OfferedKinds.NONE
        },
    )

    enum class OfferedKinds { NONE, CHAT, EMBEDDING, CHAT_AND_EMBEDDING }

    data class Offered(val count: Int, val kinds: OfferedKinds)
}

/** Times as Part 9 writes them: today as "14:02", this week as "Mon", older as "3 Nov", another year as "3 Nov 2025". */
object CourierClock {
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
    private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DATE_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    fun format(atMs: Long, nowMs: Long, zone: ZoneId): String {
        val at = Instant.ofEpochMilli(atMs).atZone(zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val day = at.toLocalDate()
        val daysAgo = today.toEpochDay() - day.toEpochDay()
        return when {
            daysAgo == 0L -> TIME.format(at)
            daysAgo in 1..6 -> DAY.format(at)
            day.year == today.year -> DATE.format(at)
            else -> DATE_YEAR.format(at)
        }
    }
}
