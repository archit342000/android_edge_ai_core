package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test

/** The words of the Courier page and its row, read from the string resources against the hand-off's (Console at Rest `docs/apps/edge.md`, edge.mjs). */
class CourierWordsTest {
    private fun s(name: String) = StringResources.get("strings_courier.xml", name)

    @Test
    fun theRowsSecondLines() {
        assertEquals("Not paired", s("courier_row_not_paired"))
        assertEquals("Off", s("courier_row_off"))
        assertEquals("Connecting…", s("courier_row_connecting"))
        assertEquals("Connected since %1\$s", s("courier_row_connected"))
        assertEquals("Waiting to retry, no network", s("courier_row_waiting_no_network"))
        assertEquals("Waiting to retry", s("courier_row_waiting"))
        assertEquals("Waiting for the server", s("courier_row_waiting_server"))
        assertEquals("Removed on the laptop", s("courier_row_removed"))
        assertEquals("Refused by the gateway", s("courier_row_refused"))
    }

    @Test
    fun theStateLine() {
        assertEquals(
            listOf("Off", "Connecting", "Connected", "Waiting to retry", "Waiting for the server", "Removed", "Refused"),
            listOf("off", "connecting", "connected", "waiting", "waiting_server", "removed", "refused").map { s("courier_state_$it") },
        )
        assertEquals("since %1\$s", s("courier_aside_since"))
        assertEquals("next try in %1\$d s", s("courier_aside_next_try"))
    }

    @Test
    fun everyStateHasItsOwnWordAndKeysUnreadableIsNotRefused() {
        val words = CourierState.entries.associateWith { s("courier_state_" + when (it) {
            CourierState.OFF -> "off"
            CourierState.CONNECTING -> "connecting"
            CourierState.CONNECTED -> "connected"
            CourierState.WAITING_TO_RETRY -> "waiting"
            CourierState.WAITING_FOR_SERVER -> "waiting_server"
            CourierState.REMOVED -> "removed"
            CourierState.REFUSED -> "refused"
            CourierState.KEYS_UNREADABLE -> "keys_unreadable"
        }) }
        assertEquals(CourierState.entries.size, words.values.toSet().size)
        assertEquals("Keys unreadable", words[CourierState.KEYS_UNREADABLE])
        assertEquals("Refused", words[CourierState.REFUSED])
        // the row says the same as the switch line for these keys
        assertEquals("Keys can’t be opened", s("courier_row_keys_unreadable"))
        assertEquals("Keys can’t be opened.", s("courier_line_keys_unreadable"))
    }

    @Test
    fun theMissingTokenNoticePointsToTheTokensTab() {
        assertEquals("Requests are refused because there is no access token. Make one on the Tokens tab.", s("courier_notice_no_token"))
    }

    @Test
    fun theNotPairedPage() {
        assertEquals(
            "Courier lets your own apps reach this phone’s models from anywhere, through your gateway. Everything is sealed, and the phone connects only while Courier is on.",
            s("courier_what"),
        )
        assertEquals("Pair with a QR code", s("courier_pair"))
        assertEquals("Opening the scanner…", s("courier_pair_busy"))
        assertEquals(
            "First run courier-admin source pair-phone on your laptop. It shows the code once. Pairing needs Google Play services.",
            s("courier_pair_hint").replace("%1\$s", s("courier_command_pair")),
        )
    }

    @Test
    fun theSwitchLines() {
        assertEquals("Courier", s("courier_switch"))
        assertEquals("One connection to your gateway. Your apps can then use this phone’s models from anywhere.", s("courier_line_offline"))
        assertEquals("Opening the connection to your gateway…", s("courier_line_connecting"))
        assertEquals("Switch off to close the connection. Nothing leaves this phone while Courier is off.", s("courier_line_online"))
        assertEquals("Courier connects again when a model is ready.", s("courier_line_waiting_server"))
        assertEquals("Pair this phone first.", s("courier_line_pair_first"))
        assertEquals("Start the server first.", s("courier_line_start_server"))
        assertEquals("Add a model first.", s("courier_line_add_model"))
        assertEquals("Wait for a model to be ready.", s("courier_line_wait_model"))
        assertEquals("Removed on the laptop.", s("courier_line_removed"))
        assertEquals("Refused by the gateway.", s("courier_line_refused"))
    }

    @Test
    fun theNotices() {
        assertEquals("No network. Courier connects again as soon as there is one.", s("courier_notice_no_network"))
        assertEquals("Couldn’t reach your gateway. Courier will keep trying.", s("courier_notice_unreachable"))
        assertEquals(
            "This phone was removed on the laptop, so Courier is off. To use it again, run courier-admin source pair-phone and scan the new code.",
            s("courier_notice_removed"),
        )
        assertEquals("The gateway refused this phone’s credentials, so Courier is off. Pair this phone again to get new ones.", s("courier_notice_refused"))
        assertEquals("That isn’t a Courier code. Run courier-admin source pair-phone on your laptop and scan the code it shows.", s("courier_notice_not_a_code"))
        assertEquals("Couldn’t open the scanner. It needs Google Play services, and this phone’s are missing or turned off.", s("courier_notice_no_scanner"))
        assertEquals(
            "That code is for a different Courier setup. This phone keeps its current keys. To pair it with the other one, forget these keys first.",
            s("courier_notice_other_setup"),
        )
        assertEquals("Compare before you answer.", s("courier_notice_compare_lead"))
        assertEquals(
            "The laptop is waiting. Answer y there only if every digit below is the same. If one differs, answer n there and forget these keys.",
            s("courier_notice_compare_rest").replace("%1\$s", s("courier_answer_yes")).replace("%2\$s", s("courier_answer_no")),
        )
    }

    @Test
    fun theActionsAndTheBatteryCard() {
        assertEquals(listOf("Try now", "Pair again", "Scan again", "Forget these keys"), listOf("try_now", "pair_again", "scan_again", "forget_these").map { s("courier_action_$it") })
        assertEquals("Keep Courier connected in the background?", s("courier_battery_title"))
        assertEquals(
            "Courier needs the phone to stay awake in the background. Without it, Android may close the connection to save battery.",
            s("courier_battery_body"),
        )
        assertEquals("Allow in background", s("courier_battery_allow"))
        assertEquals("Try again", StringResources.get("strings_server.xml", "try_again"))
    }

    @Test
    fun theFactsKeysAndQuestions() {
        assertEquals(listOf("Requests served", "Models offered", "Last connected"), listOf("requests", "models", "last_connected").map { s("courier_fact_$it") })
        assertEquals("2, chat and embedding", s("courier_models_offered").replace("%1\$d", "2").replace("%2\$s", s("courier_kinds_both")))
        assertEquals("Keys on this phone", s("courier_section_keys"))
        assertEquals(listOf("Source", "Hostname", "Fingerprint"), listOf("source", "hostname", "fingerprint").map { s("courier_key_$it") })
        assertEquals("Forget this phone’s Courier keys", s("courier_forget_title"))
        assertEquals("Deletes the keys and turns Courier off.", s("courier_forget_line"))
        assertEquals(
            "Forget this phone’s Courier keys? Courier switches off, and this phone can’t reach your gateway until you pair it again. Also run courier-admin source remove on the laptop.",
            s("courier_forget_question").replace("%1\$s", s("courier_command_remove")),
        )
        assertEquals("Forget keys", s("courier_forget_verb"))
        assertEquals("Replace this phone’s Courier keys with the new ones? Courier switches off until you turn it on again.", s("courier_replace_question"))
        assertEquals("Replace", s("courier_replace_verb"))
        assertEquals("Courier keys forgotten", s("courier_brief_forgotten"))
    }
}
