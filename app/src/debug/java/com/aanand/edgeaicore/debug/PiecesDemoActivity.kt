package com.aanand.edgeaicore.debug

import android.os.Bundle
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.aanand.edgeaicore.ConfirmRowGroup
import com.aanand.edgeaicore.ConfirmRowView
import com.aanand.edgeaicore.ConsoleUi
import com.aanand.edgeaicore.DropdownOption
import com.aanand.edgeaicore.DropdownView
import com.aanand.edgeaicore.OptionState
import com.aanand.edgeaicore.R

/**
 * Debug builds only: shows the confirm row and the drop-down on one page, so each can be captured on the emulator beside its
 * hand-off screen (`model-remove`, `tests-pick`) before a screen uses it. Start it with
 * `adb shell am start -n com.aanand.edgeaicore/.debug.PiecesDemoActivity [--ez ask true] [--ez busy true] [--ez ask2 true] [--ez sheet true] [--es chosen <id>]`:
 * `ask` opens the row as the question, `busy` then presses its red verb, `ask2` asks a second row (the first goes back to resting), `sheet` opens the drop-down's sheet.
 */
class PiecesDemoActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pieces_demo)
        val ui = ConsoleUi(this, findViewById<FrameLayout>(R.id.demo_host))

        // Two rows share one group, so only one asks at a time (ConfirmRowGroup).
        val group = ConfirmRowGroup<ConfirmRowView> { it.keep() }
        val row = findViewById<ConfirmRowView>(R.id.demo_confirm_row)
        val second = findViewById<ConfirmRowView>(R.id.demo_confirm_row_second)
        if (intent.getBooleanExtra(EXTRA_ASK, false)) {
            row.ask(ui, getString(R.string.demo_question), getString(R.string.demo_remove), getString(R.string.demo_removing), group, onVerb = {})
            if (intent.getBooleanExtra(EXTRA_BUSY, false)) row.findViewById<android.view.View>(R.id.btn_confirm_verb).performClick()
        }
        // `ask2` asks the second row after the first: the first goes back to resting (unless it is busy).
        if (intent.getBooleanExtra(EXTRA_ASK_SECOND, false)) {
            second.ask(ui, getString(R.string.demo_question_second), getString(R.string.demo_remove), getString(R.string.demo_removing), group, onVerb = {})
        }

        val chat = getString(R.string.demo_kind_chat)
        val embedding = getString(R.string.demo_kind_embedding)
        val options = listOf(
            DropdownOption(CHAT, "gemma-4-e4b", getString(R.string.demo_detail_chat_large), chat, R.drawable.ic_nav_backend, OptionState.READY),
            DropdownOption(SMALL, "qwen3-0.6b", getString(R.string.demo_detail_chat_small), chat, R.drawable.ic_nav_backend, OptionState.NOT_LOADED),
            DropdownOption(EMBEDDING, "embeddinggemma-2-740m", getString(R.string.demo_detail_embedding), embedding, R.drawable.ic_nav_backend, OptionState.READY),
        )
        val dropdown = findViewById<DropdownView>(R.id.demo_dropdown)
        dropdown.bind(getString(R.string.demo_label), options, intent.getStringExtra(EXTRA_CHOSEN) ?: CHAT) { }
        if (intent.getBooleanExtra(EXTRA_SHEET, false)) dropdown.post { dropdown.open() }
    }

    companion object {
        const val EXTRA_ASK = "ask"
        const val EXTRA_ASK_SECOND = "ask2"
        const val EXTRA_BUSY = "busy"
        const val EXTRA_SHEET = "sheet"
        const val EXTRA_CHOSEN = "chosen"
        private const val CHAT = "gemma-4-e4b"
        private const val SMALL = "qwen3-0.6b"
        private const val EMBEDDING = "embeddinggemma-2-740m"
    }
}
