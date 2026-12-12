package com.aanand.edgeaicore

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.FontRes
import androidx.core.content.res.ResourcesCompat
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.architanand.console.views.R as ConsoleR

/**
 * The typefaces the views really resolve to, on a device: headings in Sora, labels and addresses in JetBrains Mono, the rest in
 * Instrument Sans (the theme's `fontFamily` once overrode every text appearance; `ThemeFontTest` guards its source).
 */
class TypefaceTest {
    private fun ActivityScenario<MainActivity>.onActivity(check: (MainActivity) -> Unit) {
        var failure: Throwable? = null
        onActivity {
            try {
                check(it)
            } catch (e: Throwable) {
                failure = e
            }
        }
        failure?.let { throw it }
    }

    private fun expected(activity: MainActivity, @FontRes font: Int): Typeface = requireNotNull(ResourcesCompat.getFont(activity, font))

    private fun assertFont(activity: MainActivity, what: String, view: TextView, @FontRes font: Int) =
        assertEquals("$what resolves to ${activity.resources.getResourceEntryName(font)}", expected(activity, font), view.typeface)

    private fun textViews(root: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (root is TextView) out.add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) textViews(root.getChildAt(i), out)
        return out
    }

    @Test
    fun headingsAreSoraLabelsAndAddressesAreMonoAndTheRestIsInstrumentSans() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFont(activity, "the headline", activity.findViewById(R.id.tv_headline), R.font.sora_bold)
                assertFont(activity, "the status label", activity.findViewById(R.id.tv_status_word), R.font.jetbrains_mono_regular)
                assertFont(activity, "the address line", activity.findViewById(R.id.tv_server_address), R.font.jetbrains_mono_regular)
                assertFont(activity, "the Add model button", activity.findViewById(R.id.btn_select_model_main), R.font.instrument_sans_medium)
                assertFont(activity, "the Run server label", activity.findViewById(R.id.switch_enable_server), R.font.instrument_sans_medium)
                assertFont(activity, "the log", activity.findViewById(R.id.tv_logs), R.font.jetbrains_mono_regular)
                assertFont(activity, "a plain line", activity.findViewById(R.id.tv_status), R.font.instrument_sans_regular)

                val inflater = LayoutInflater.from(activity)
                val card = inflater.inflate(R.layout.view_explain_card, null)
                assertFont(activity, "an explain card's title", card.findViewById(R.id.tv_explain_title), R.font.sora_semibold)
                val sheet = inflater.inflate(R.layout.sheet_confirm, null)
                // Replace token and Delete token both ask in this sheet (ConsoleUi.confirm): its title is Sora SemiBold at the heading size of
                // the hand-off's drawing (22).
                val sheetTitle = sheet.findViewById<TextView>(R.id.tv_sheet_title)
                sheetTitle.text = activity.getString(R.string.replace_token_title)
                assertFont(activity, "the Replace sheet's question", sheetTitle, R.font.sora_semibold)
                sheetTitle.text = activity.getString(R.string.delete_token_title)
                assertFont(activity, "the Delete sheet's question", sheetTitle, R.font.sora_semibold)
                assertEquals(
                    "the sheet title's size", activity.resources.getDimension(ConsoleR.dimen.console_text_section), sheetTitle.textSize, 0.5f,
                )

                // The typewriter labels of the Backend tab.
                val all = textViews(activity.window.decorView)
                for (res in listOf(R.string.section_engine, R.string.section_encoders)) {
                    val label = all.firstOrNull { it.text.toString().equals(activity.getString(res), ignoreCase = true) }
                    assertNotNull("no label for ${activity.getString(res)}", label)
                    assertFont(activity, "the label ${activity.getString(res)}", requireNotNull(label), R.font.jetbrains_mono_regular)
                }
                assertFont(activity, "the SAVED label", activity.findViewById(R.id.tv_settings_state), R.font.jetbrains_mono_regular)
                // The typewriter labels of the Tokens tab.
                for (res in listOf(R.string.section_api_token, R.string.section_backup)) {
                    val label = all.firstOrNull { it.text.toString().equals(activity.getString(res), ignoreCase = true) }
                    assertNotNull("no label for ${activity.getString(res)}", label)
                    assertFont(activity, "the label ${activity.getString(res)}", requireNotNull(label), R.font.jetbrains_mono_regular)
                }
                // The bottom bar's labels are Instrument Sans (medium when selected).
                val nav = textViews(activity.findViewById(R.id.bottom_navigation)).filter { it.text.isNotEmpty() }
                assertTrue(nav.isNotEmpty())
                // Material builds its own Typeface for these labels, so equality with the font file does not hold: they must not be
                // a heading or a typewriter face.
                val others = listOf(R.font.sora_bold, R.font.sora_semibold, R.font.jetbrains_mono_regular).map { expected(activity, it) }
                for (label in nav) assertEquals("the bar label ${label.text}", false, label.typeface in others)
            }
        }
    }
}
