package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Nothing is dimmed with alpha (rule book 7.1 "Switched off", 3.3 rule 7): a switched-off control is the well with muted words (an Outline button also has no edge).
 * Reads the app's resource files and Kotlin sources from disk, as `ConsoleTokensTest` does.
 */
class OffLookTest {

    @Test
    fun noSelectorDimsAnOffStateWithAlpha() {
        for (file in colourFiles()) {
            for (item in items(file)) {
                if (item.getAttribute(ENABLED) == "false") {
                    assertFalse("${file.name}: a switched-off item sets android:alpha", item.hasAttribute(ALPHA))
                }
            }
        }
    }

    @Test
    fun everyControlSelectorStartsWithTheSolidOffLook() {
        for ((name, colour) in OFF_LOOK) {
            val first = items(File(RES_DIR, "color/$name.xml")).first()
            assertEquals("$name: the first item is the switched-off one", "false", first.getAttribute(ENABLED))
            assertEquals("$name: switched off", colour, first.getAttribute(COLOUR))
            assertFalse("$name: switched off with alpha", first.hasAttribute(ALPHA))
        }
    }

    @Test
    fun theTextBoxAndTheLogBoxAreOpaqueSoNoDotShowsThroughThem() {
        val textBox = File(RES_DIR, "drawable/text_box.xml").readText()
        assertFalse("the text box is filled with a see-through glass", textBox.contains("consoleGlass"))
        // Every state's box (not its 3 dp focus halo, which is outside the drawn box) is the opaque glass: rest, error, focus and off keep one each.
        assertTrue(Regex("@color/console_solid_glass_strong").findAll(textBox).count() >= 3)
        // The night code colour is half see-through: the log box lays it over a solid base.
        val codeBox = File(RES_DIR, "drawable/code_box.xml").readText()
        assertTrue("the log box has no solid base", codeBox.indexOf("@color/console_solid_pop") in 0 until codeBox.indexOf("@color/console_code_bg"))
    }

    @Test
    fun theAlphaValuesAreGone() {
        val pieces = File(RES_DIR, "values/pieces.xml").readText()
        for (name in listOf("switched_off_alpha", "input_switched_off_alpha", "fold_surface_mix")) {
            assertFalse("pieces.xml still defines $name", pieces.contains("name=\"$name\""))
        }
        assertFalse("the fold is see-through", items(File(RES_DIR, "color/console_fold_surface.xml")).any { it.hasAttribute(ALPHA) })
    }

    @Test
    fun noStyleOrLayoutSetsAlpha() {
        val values = RES_DIR.listFiles { f: File -> f.isDirectory && f.name.startsWith("values") }!!.flatMap { it.listFiles()!!.toList() }
        assertTrue("no values files found", values.any { it.name == "styles.xml" } && values.any { it.name == "themes.xml" })
        for (file in values) assertFalse("${file.path}: a style sets android:alpha", file.readText().contains("\"android:alpha\""))
        val layouts = RES_DIR.listFiles { f: File -> f.isDirectory && f.name.startsWith("layout") }!!.flatMap { it.listFiles()!!.toList() }
        assertTrue("no layouts found", layouts.isNotEmpty())
        for (layout in layouts) assertFalse("${layout.path} sets android:alpha", layout.readText().contains("android:alpha="))
    }

    @Test
    fun kotlinSetsAlphaOnlyForTheSphereAndTheWorkingMovements() {
        val sources = File(SRC_DIR).walk().filter { it.extension == "kt" }.toList()
        assertTrue("no Kotlin sources found", sources.isNotEmpty())
        val found = sources.flatMap { file ->
            file.readLines().map { it.trim() }.filter { ALPHA_SET.containsMatchIn(it) && !ALPHA_DECLARED.containsMatchIn(it) }
                .map { file.name to it }
        }.toSet()
        val unexpected = found - ALLOWED_ALPHA
        assertTrue("alpha set outside the sphere and the working movements: $unexpected", unexpected.isEmpty())
    }

    @Test
    fun theKotlinGuardSeesEveryFormOfAlpha() {
        for (line in listOf("button.alpha = 0.45f", "alpha = 0.5f", "view.setAlpha(0.5f)", "view.animate().alpha(0f)")) {
            assertTrue("the guard misses \"$line\"", ALPHA_SET.containsMatchIn(line))
        }
        for (line in listOf("if (a.alpha == 1f) return", "val alpha = 0.5f", "override fun setAlpha(alpha: Int) {")) {
            assertTrue("the guard counts \"$line\"", !ALPHA_SET.containsMatchIn(line) || ALPHA_DECLARED.containsMatchIn(line))
        }
    }

    private fun colourFiles(): List<File> = File(RES_DIR, "color").listFiles { f -> f.extension == "xml" }!!.toList()
        .also { assertTrue("no colour selectors found", it.isNotEmpty()) }

    private fun items(file: File): List<Element> {
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("item")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    companion object {
        private val RES_DIR = File("src/main/res")
        private const val SRC_DIR = "src/main/java"
        private const val ENABLED = "android:state_enabled"
        private const val ALPHA = "android:alpha"
        private const val COLOUR = "android:color"
        private const val WELL = "@color/solid_well"
        private const val MUTED = "@color/console_muted"

        /** The selectors of every control, and the colour each must take when switched off: the well, muted words, or as noted. */
        private val OFF_LOOK = mapOf(
            "console_btn_main_bg" to WELL, "console_btn_danger_bg" to WELL, "console_btn_quiet_bg" to WELL, "console_btn_clear_bg" to WELL,
            "console_switch_track" to WELL,
            // The Outline button's edge goes when it is switched off, leaving the well (the library's border-color: transparent).
            "console_btn_outline_stroke" to "@android:color/transparent",
            "console_btn_quiet_fg" to MUTED, "console_btn_on_fill_fg" to MUTED, "console_btn_outline_fg" to MUTED,
            "console_btn_plain_fg" to MUTED, "console_segment_text" to MUTED, "console_input_text" to MUTED,
            // A switch that is off for good takes the paler knob (the hand-off, "Off means the well and muted words").
            "console_switch_thumb" to "@color/console_edge_strong",
            // An icon button: the well, and its drawing drops to edge-strong (rule book 7.1, "Switched off").
            "console_icon_btn_bg" to WELL, "console_icon_btn_fg" to "@color/console_edge_strong",
        )

        /** An alpha being set: an assignment (not a comparison), a setter call, or an animation to an alpha. */
        private val ALPHA_SET = Regex("""(^|[^\w])alpha\s*=(?!=)|setAlpha\(|\.alpha\(""")

        /** A declaration or override named alpha, which sets nothing. */
        private val ALPHA_DECLARED = Regex("""\b(val|var)\s+alpha\b|fun setAlpha\(""")

        /** Where the app sets an alpha: the status light's pulse and the working dots (rule book 7.12), the sphere's paint. */
        private val ALLOWED_ALPHA = setOf(
            "ConsoleUi.kt" to "addLoop(light) { t -> light.alpha = LoopFrames.ledAlpha(t, period, low) }",
            "ConsoleUi.kt" to "dot.alpha = LoopFrames.dotBounce(t, dotPeriod, delay, dotRestAlpha, 1f, dotPeakAt, dotRestFrom, dotEase)",
            "ConsoleUi.kt" to "key.alpha = 1f",
            "ConsoleUi.kt" to "paint.alpha = alpha",
            "TickRuleDrawable.kt" to "paint.alpha = alpha",
            "DotSphereView.kt" to "paint.alpha = (maths.alpha[i] * alphaScale * show * FULL_ALPHA).toInt().coerceIn(0, FULL_ALPHA)",
            "DotSphereView.kt" to "paint.alpha = (stars.alpha[i] * layer * FULL_ALPHA).toInt().coerceIn(0, FULL_ALPHA)",
        )
    }
}
