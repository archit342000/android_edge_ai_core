package com.aanand.edgeaicore

import dev.architanand.console.sphere.SphereKinds
import dev.architanand.console.sphere.SphereRules
import dev.architanand.console.sphere.SphereStrength
import dev.architanand.console.tokens.ConsoleTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Checks the Console at Rest values the app draws with against `ConsoleTokens` (the design system's generated Kotlin
 * object): the views library's resources (`@color/console_*`, `@dimen/console_*`, `@integer/console_time_*`), the
 * values the library does not hold, which the app keeps in `type.xml` and `pieces.xml`, and that the app never defines
 * a library name again. Text stays readable on every surface it is drawn on, with the dots at the `sphere` library's
 * strengths.
 */
class ConsoleTokensTest {

    private val libraryDir: File = System.getProperty(LIBRARY_RES_PROPERTY)?.let(::File)?.takeIf { it.isDirectory }
        ?: error("System property $LIBRARY_RES_PROPERTY must name the views library's res directory (set in app/build.gradle.kts)")
    private val libraryDay = Resources(File(libraryDir, "values"))
    private val libraryNight = Resources(File(libraryDir, "values-night"))
    private val appDay = Resources(File(RES_DIR, "values"))
    private val appNight = Resources(File(RES_DIR, "values-night"))

    /** Android's lookup order: a night value before a day one, the app's before the library's. */
    private val day = Lookup(listOf(appDay, libraryDay))
    private val night = Lookup(listOf(appNight, libraryNight, appDay, libraryDay))

    @Test
    fun everyColourMatchesForDayAndNight() {
        for ((palette, res) in listOf(ConsoleTokens.day to day, ConsoleTokens.night to night)) {
            for (field in ConsoleTokens.Palette::class.java.declaredFields) {
                field.isAccessible = true
                val value = field.get(palette)
                when {
                    field.name == "dots" ->
                        (value as List<*>).forEachIndexed { i, v -> assertColour(res, "console_dot_${i + 1}", v as Long) }
                    value is Long -> assertColour(res, "console_${snake(field.name)}", value)
                    value is String -> Unit // the CSS shadows; Android uses the elevations instead
                    else -> fail("Unexpected Palette field ${field.name}")
                }
            }
        }
        assertColour(day, "console_code_keyword", ConsoleTokens.Code.keyword)
        assertColour(day, "console_code_string", ConsoleTokens.Code.string)
        assertColour(day, "console_code_comment", ConsoleTokens.Code.comment)
        assertColour(day, "console_code_line_number", ConsoleTokens.Code.lineNumber)
    }

    @Test
    fun theAppDefinesNoLibraryValueAgain() {
        for (app in listOf(appDay, appNight)) {
            for (library in listOf(libraryDay, libraryNight)) {
                val again = app.names() intersect library.names()
                assertTrue("The app defines library values again: $again", again.isEmpty())
            }
        }
    }

    @Test
    fun spacingSizesAndCornersMatch() {
        ConsoleTokens.space.forEach { assertNumber(day, "console_space_$it", it.toDouble()) }
        assertNumber(day, "console_page_padding_phone", ConsoleTokens.PagePadding.phone.toDouble())
        assertNumber(day, "console_page_padding", ConsoleTokens.PagePadding.other.toDouble())
        assertNumber(day, "console_touch_phone", ConsoleTokens.Size.Touch.phone.toDouble())
        assertNumber(day, "console_touch", ConsoleTokens.Size.Touch.other.toDouble())
        assertNumber(day, "console_status_light", ConsoleTokens.Size.statusLight.toDouble())
        assertNumber(day, "console_measure", ConsoleTokens.Size.measure.toDouble())
        assertNumber(day, "console_side_panel", ConsoleTokens.Size.sidePanel.toDouble())
        assertNumber(day, "console_rail", ConsoleTokens.Size.rail.toDouble())
        for ((name, corners) in listOf(
            "small" to ConsoleTokens.Radius.small, "control" to ConsoleTokens.Radius.control,
            "panel" to ConsoleTokens.Radius.panel, "sheet" to ConsoleTokens.Radius.sheet,
        )) {
            assertNumber(day, "console_radius_${name}_top_left", corners.topLeft.toDouble())
            assertNumber(day, "console_radius_${name}_top_right", corners.topRight.toDouble())
            assertNumber(day, "console_radius_${name}_bottom_right", corners.bottomRight.toDouble())
            assertNumber(day, "console_radius_${name}_bottom_left", corners.bottomLeft.toDouble())
        }
    }

    @Test
    fun lettering() {
        for ((name, style) in TEXT_STYLES) {
            assertNumber(day, "console_text_$name", style.sizeMin.toDouble())
            if (style.sizeMax != style.sizeMin) assertNumber(day, "console_text_${name}_max", style.sizeMax.toDouble())
            assertNumber(day, "console_text_${name}_weight", style.weight.toDouble())
            if (style.tracking != 0.0) assertNumber(day, "console_text_${name}_tracking", style.tracking)
            style.lineHeight?.let { assertNumber(day, "console_text_${name}_line_height", it) }
        }
        val fontFiles = mapOf(
            ConsoleTokens.Font.DISPLAY to mapOf(600 to "sora_semibold", 700 to "sora_bold"),
            ConsoleTokens.Font.TEXT to mapOf(
                400 to "instrument_sans_regular", 500 to "instrument_sans_medium", 600 to "instrument_sans_semibold",
            ),
            ConsoleTokens.Font.MONO to mapOf(400 to "jetbrains_mono_regular", 500 to "jetbrains_mono_medium"),
        )
        for (font in ConsoleTokens.Font.entries) {
            for (w in font.weights) {
                val file = fontFiles.getValue(font)[w] ?: error("No font file mapped for $font $w")
                assertTrue("$file.ttf is missing", File(RES_DIR, "font/$file.ttf").isFile)
            }
        }
    }

    @Test
    fun theThreeCurvesMatch() {
        val curves = ConsoleTokens.Motion.Curve
        for ((name, points) in listOf("spring" to curves.spring, "liquid" to curves.liquid, "pop" to curves.pop)) {
            val file = File(RES_DIR, "interpolator/ease_$name.xml")
            val e = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
            val actual = listOf("controlX1", "controlY1", "controlX2", "controlY2").map { e.getAttribute("android:$it").toDouble() }
            assertEquals("curve $name", points, actual)
        }
    }

    @Test
    fun theHelperLinesOfEveryTabTakeTheBodyLineHeight() {
        // (The Server page's count follows `server`: the model row and the facts moved out, the row's state line is in row_server_model; Courier's row adds one. Courier's page has its hint, switch line, three key labels and Forget line, and the aside of its state line.)
        // Small helper lines are 1.6 tall wherever a tab has them; nav labels and the status line's aside keep the plain small text.
        for ((file, lines) in mapOf("page_tokens.xml" to 3, "page_server.xml" to 3, "fold_diagnostics_body.xml" to 4, "page_courier.xml" to 6)) {
            val page = File(RES_DIR, "layout/$file").readText()
            val plain = Regex("TextAppearance\\.Console\\.Small\"").findAll(page).count()
            assertEquals("$file: plain Small lines (only the status line's aside may be one)", if (file == "page_server.xml" || file == "page_courier.xml") 1 else 0, plain)
            assertTrue("$file: helper lines at 1.6", Regex("TextAppearance\\.Console\\.Small\\.Lines").findAll(page).count() == lines)
        }
        assertTrue(File(RES_DIR, "layout/page_server.xml").readText().contains("android:id=\"@+id/tv_status_aside\""))
        assertTrue(File(RES_DIR, "layout/page_courier.xml").readText().contains("android:id=\"@+id/tv_courier_aside\""))
    }

    @Test
    fun lineHeightsAreTheTextSizeTimesTheTokenFactor() {
        for (style in listOf("greeting", "page", "body", "code")) {
            assertNumber(day, "line_height_$style", day.number("console_text_$style") * day.number("console_text_${style}_line_height"))
        }
        // Small helper lines take the body factor.
        assertNumber(day, "line_height_small", day.number("console_text_small") * day.number("console_text_body_line_height"))
    }

    @Test
    fun motionShadowsGlassAndSphereNumbers() {
        val duration = ConsoleTokens.Motion.Duration
        val durations = listOf(
            "fast" to duration.fast, "base" to duration.base, "slow" to duration.slow, "enter" to duration.enter, "greet" to duration.greet,
        )
        for ((key, ms) in durations) {
            assertNumber(day, "console_time_$key", ms.toDouble())
        }
        assertNumber(day, "console_breakpoint_tablet", ConsoleTokens.Breakpoint.tablet[0].toDouble())
        assertNumber(day, "console_breakpoint_computer", ConsoleTokens.Breakpoint.computer[0].toDouble())
        assertNumber(day, "console_elevation_rest", ConsoleTokens.Elevation.rest.toDouble())
        assertNumber(day, "console_elevation_lift", ConsoleTokens.Elevation.lift.toDouble())
        assertNumber(day, "console_glass_frost", ConsoleTokens.Glass.frost)
        assertNumber(day, "console_glass_float_blur", ConsoleTokens.Glass.floatBlur.toDouble())
        assertNumber(day, "console_glass_panel_blur", ConsoleTokens.Glass.panelBlur)
        assertNumber(day, "console_glass_saturate", ConsoleTokens.Glass.saturate)
    }

    /**
     * A piece's own numbers in `pieces.xml`: those with a `tokens.json` key against `ConsoleTokens`, the others against the
     * number their source gives (the hand-off's drawings in `design-review/apps/edge.mjs`, the library's CSS, the rule book).
     */
    @Test
    fun pieceNumbersMatchTheirSources() {
        assertNumber(day, "piece_touch", ConsoleTokens.Piece.Height.Control.phone.toDouble())
        assertNumber(day, "button_stroke", ConsoleTokens.Piece.outlineWidth.toDouble())
        assertNumber(day, "button_icon_size", ConsoleTokens.Piece.Icon.row.toDouble())
        assertNumber(day, "brief_icon_size", ConsoleTokens.Piece.Icon.row.toDouble())
        assertNumber(day, "row_icon_size", ConsoleTokens.Piece.Icon.row.toDouble())
        assertNumber(day, "brief_duration_ms", ConsoleTokens.Piece.BriefMessage.ms.toDouble())
        assertNumber(day, "switch_track_width", ConsoleTokens.Piece.Switch.width.toDouble())
        assertNumber(day, "switch_track_height", ConsoleTokens.Piece.Switch.height.toDouble())
        val knob = day.number("switch_track_height") - 2 * day.number("switch_thumb_inset")
        assertEquals("switch knob", ConsoleTokens.Piece.Switch.knob.toDouble(), knob, 0.0)
        assertNumber(day, "switch_track_radius", ConsoleTokens.Piece.Switch.Radius.topLeft.toDouble())
        assertNumber(day, "switch_track_radius_bottom_left", ConsoleTokens.Piece.Switch.Radius.bottomLeft.toDouble())
        // .ui-notice: the action sits under the words, in line with them: indented by the light and the gap.
        val indent = day.number("console_status_light") + day.number("console_space_12")
        // edge.mjs secret(): the eye sits inside the text box's halo and edge.
        assertEquals("secret box inset", day.number("input_focus_halo") + day.number("input_stroke"), day.number("secret_box_inset"), 0.0)
        assertEquals("notice action indent", indent, day.number("notice_action_indent"), 0.0)
        val fromTheirSources = mapOf(
            "notice_action_padding_top" to 2.0, "notice_action_padding_bottom" to 4.0, // edge.mjs fail()
            "notice_bad_edge_mix" to 0.45, // .ui-notice--bad: color-mix(bad 45%)
            "sheet_padding_top" to 10.0, "sheet_padding_bottom" to 28.0, // edge.mjs sheet(): padding 10 16 28
            "sheet_handle_width" to 36.0, "sheet_handle_height" to 4.0, "sheet_handle_radius" to 2.0, // rule book Part 6
            "explain_card_padding" to 14.0, "explain_card_gap" to 10.0, "explain_button_padding" to 6.0, // edge.mjs explain()
            "drawing_size" to 44.0, // edge.mjs tokens-empty, drawing('empty', 44)
            "models_empty_padding_top" to 40.0, "models_empty_text_max_width" to 320.0, "model_chevron_size" to 16.0, // edge.mjs models-empty: padding 40px, max-width 20rem
            "hero_line_max_width" to 336.0, // edge.mjs hero(): max-width 21rem
            "rail_tile" to 48.0, // docs/apps/edge.md "Server on a tablet (rail)": each tab in the rail is 48 by 48
            "settings_measure" to 640.0, // rule book 2.3 (a reading column, CAR-2): 40rem
            "server_measure" to 512.0, // edge.mjs W(): the column's max-width 32rem
            "brand_head_height" to 44.0, "brand_head_padding" to 8.0, "brand_head_gap" to 10.0, "brand_head_margin_bottom" to 8.0, // kit.css .brand
            "brand_mark_size" to 26.0, // kit.css navx(): mark(26); rule book 2.8 rule 9
            "rows_padding_vertical" to 10.0, "rows_padding_horizontal" to 14.0, // :is(.ui-rows--ruled, .ui-rows--boxed) .ui-row: padding 10px 14px
            "secret_text_shown" to 11.5, // edge.mjs secret(): font-size 11.5 shown
            "icon_button_padding" to 0.0, // .ui-icon-button: padding 0
        )
        for ((name, value) in fromTheirSources) assertNumber(day, name, value)
        // Design ruling: the light sits 8 from its word; its box already holds the halo past the light.
        assertNumber(day, "status_light_word_gap", 8.0 - day.number("status_light_halo"))
        val drawing = day.number("drawing_size")
        assertTrue("a small drawing is 44 to 60 across (rule book 2.7)", drawing in 44.0..60.0)
    }

    /**
     * The sphere's geometry lives in the `sphere` library's `SphereRules` as numbers, while `tokens.json` states it in words
     * (`sphere.radius`, `sphere.stretch`, `sphere.spacing`). Each number must appear in its formula, so the two cannot drift.
     */
    @Test
    fun theSphereLibraryNumbersAgreeWithTheFormulasInWords() {
        fun inFormula(formula: String, value: Number) {
            val text = value.toString().removeSuffix(".0")
            assertTrue("$text is not in \"$formula\"", formula.contains(text))
        }
        inFormula(ConsoleTokens.Sphere.Radius.phone, SphereRules.RADIUS_PHONE_FACTOR)
        inFormula(ConsoleTokens.Sphere.Radius.computer, SphereRules.RADIUS_COMPUTER_FACTOR)
        inFormula(ConsoleTokens.Sphere.Radius.computer, SphereRules.RADIUS_COMPUTER_MIN_DP)
        inFormula(ConsoleTokens.Sphere.stretch, SphereRules.STRETCH_FACTOR)
        inFormula(ConsoleTokens.Sphere.stretch, SphereRules.STRETCH_CAP)
        inFormula(ConsoleTokens.Sphere.spacing, SphereRules.GOLDEN_ANGLE)
    }

    /** The opaque fills for controls are the library's translucent well and soft blue laid over the page colour (rule book 3.3 rule 2). */
    @Test
    fun theSolidFillsAreTheTranslucentOnesOverThePage() {
        for ((mode, palette, lookup) in listOf(Triple("day", ConsoleTokens.day, day), Triple("night", ConsoleTokens.night, night))) {
            val bg = argb(palette.bg)
            for ((name, library) in listOf("solid_well" to palette.well, "solid_accent_soft" to palette.accentSoft)) {
                val expected = over(argb(library), bg)
                val actual = argb(lookup.raw(name))
                assertEquals("$name $mode is opaque", 1.0, actual[3], 0.0)
                for (channel in 0..2) assertEquals("$name $mode channel $channel", expected[channel], actual[channel], 1.0)
            }
        }
    }

    /**
     * Text must reach 4.5 to 1 on every surface it is drawn on (rule book 2.1). Solid surfaces are checked as they are.
     * A translucent surface is checked over its worst case: the page with the brightest-to-darkest dot under it, at reading
     * strength and the dot's alpha cap. A blurred surface spreads a dot over its blur radius, so the dot's strength is cut by
     * (dot radius / (dot radius + blur))^2, using the largest dot the sphere draws.
     */
    @Test
    fun textContrastOnEverySurface() {
        val maxDot = ((SphereRules.DOT_SIZE_MIN + SphereRules.DOT_SIZE_RANGE) * SphereRules.dotSizeScale).toDouble()
        val panelBlur = ConsoleTokens.Glass.panelBlur
        val floatBlur = ConsoleTokens.Glass.floatBlur.toDouble()
        for ((mode, palette, dark) in listOf(Triple("day", ConsoleTokens.day, false), Triple("night", ConsoleTokens.night, true))) {
            val bg = argb(palette.bg)
            val dots = palette.dots.map(::argb)
            // The sphere library's reading strength (before the phone factor, the stronger case) and its depth alpha cap.
            val read = (SphereStrength.target(SphereKinds.Kind.READING, dark, phone = false) * SphereRules.depthAlphaCap(dark)).toDouble()
            fun under(blur: Double) = dots.map { over(it, bg, read * (maxDot / (maxDot + blur)).pow(2)) }
            val panel = under(panelBlur).map { over(argb(palette.glassOpen), it) }
            val surfaces = mapOf(
                "glassOpen" to panel,
                "glassStrong on glassOpen" to panel.map { over(argb(palette.glassStrong), it) },
                "glass" to under(floatBlur).map { over(argb(palette.glass), it) },
                "pop" to under(floatBlur).map { over(argb(palette.pop), it) },
                "solid glassOpen" to listOf(argb(palette.solidGlassOpen)),
                "solid glassStrong" to listOf(argb(palette.solidGlassStrong)),
                "solid glass" to listOf(argb(palette.solidGlass)),
                "solid pop" to listOf(argb(palette.solidPop)),
            )
            val tints = mapOf(
                "accentSoft on glassOpen" to panel.map { over(argb(palette.accentSoft), it) },
                "well on glassOpen" to panel.map { over(argb(palette.well), it) },
                "accentSoft on solid glassOpen" to listOf(over(argb(palette.accentSoft), argb(palette.solidGlassOpen))),
                "well on solid glassOpen" to listOf(over(argb(palette.well), argb(palette.solidGlassOpen))),
                // A switched-off control in a card, a notice or a sheet, and the chosen side-by-side pick there (rule book 3.3 rule 24).
                "well on pop" to listOf(over(argb(palette.well), argb(palette.pop))),
                "accentSoft on pop" to listOf(over(argb(palette.accentSoft), argb(palette.pop))),
            )
            // Words bare on the open sphere sit on the page colour: the dots give way, none is drawn under them (rule 3.3).
            val clearSpace = listOf(bg)

            val texts = mapOf(
                "fg" to palette.fg, "muted" to palette.muted, "accentText" to palette.accentText,
                "ok" to palette.ok, "warn" to palette.warn, "bad" to palette.bad,
            )
            for ((text, colour) in texts) {
                for ((name, under) in surfaces) assertReadable("$mode $text on $name", argb(colour), under)
            }
            for (text in listOf("fg", "muted", "accentText")) {
                for ((name, under) in tints) assertReadable("$mode $text on $name", argb(texts.getValue(text)), under)
            }
            for (text in listOf("fg", "muted")) assertReadable("$mode $text on the open sphere's clear space", argb(texts.getValue(text)), clearSpace)
            assertReadable("$mode accentFg on accent", argb(palette.accentFg), listOf(argb(palette.accent)))
            assertReadable("$mode accentFg on badSolid", argb(palette.accentFg), listOf(argb(palette.badSolid)))
            assertReadable(
                "$mode codeFg on codeBg", argb(palette.codeFg),
                (surfaces.getValue("glassOpen") + surfaces.getValue("solid glassOpen")).map { over(argb(palette.codeBg), it) },
            )
        }
    }

    private fun assertReadable(what: String, text: DoubleArray, backgrounds: List<DoubleArray>) {
        for (b in backgrounds) {
            val ratio = contrast(text, b)
            if (ratio < MIN_CONTRAST) fail("$what: contrast ${"%.2f".format(ratio)} is below $MIN_CONTRAST")
        }
    }

    private fun assertColour(res: Lookup, name: String, token: Long) {
        val expected = argb(token)
        val actual = argb(res.raw(name))
        for (i in 0..3) assertEquals("$name channel $i", expected[i], actual[i], 0.0)
    }

    private fun assertNumber(res: Lookup, name: String, expected: Double) {
        val actual = res.number(name)
        assertTrue("$name is $actual, ConsoleTokens says $expected", abs(actual - expected) <= 1e-6 * max(1.0, abs(expected)))
    }

    /** The named values of one resource directory (empty when the directory does not exist). */
    private class Resources(dir: File) {
        val values = HashMap<String, String>()

        init {
            dir.listFiles { f -> f.extension == "xml" }?.forEach { file ->
                val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                val nodes = doc.documentElement.childNodes
                for (i in 0 until nodes.length) {
                    val e = nodes.item(i) as? Element ?: continue
                    val name = e.getAttribute("name")
                    if (name.isNotEmpty()) values[name] = e.textContent.trim()
                }
            }
        }

        fun names(): Set<String> = values.keys
    }

    /** Resource directories searched in order, as Android resolves a name; `@type/name` references are followed. */
    private class Lookup(private val order: List<Resources>) {
        fun raw(name: String): String {
            val v = order.firstNotNullOfOrNull { it.values[name] } ?: error("No resource named $name")
            return if (v.startsWith("@")) raw(v.substringAfter('/')) else v
        }

        fun number(name: String): Double = raw(name).removeSuffix("dp").removeSuffix("sp").toDouble()
    }

    private fun snake(key: String) = key.replace(Regex("([A-Z])")) { "_" + it.value.lowercase() }

    /** A `ConsoleTokens` colour (0xAARRGGBB) as r, g, b in 0..255 and a in 0..1. */
    private fun argb(v: Long): DoubleArray = doubleArrayOf(
        ((v shr 16) and 0xFF).toDouble(), ((v shr 8) and 0xFF).toDouble(), (v and 0xFF).toDouble(), ((v shr 24) and 0xFF) / 255.0,
    )

    /** Android `#AARRGGBB` as r, g, b in 0..255 and a in 0..1. */
    private fun argb(v: String): DoubleArray {
        require(v.length == 9) { "Expected #AARRGGBB, got $v" }
        return doubleArrayOf(hex(v, 3), hex(v, 5), hex(v, 7), hex(v, 1) / 255.0)
    }

    private fun hex(v: String, at: Int) = v.substring(at, at + 2).toInt(16).toDouble()

    private fun over(top: DoubleArray, base: DoubleArray, alpha: Double = top[3]) =
        DoubleArray(4) { if (it == 3) 1.0 else top[it] * alpha + base[it] * (1 - alpha) }

    private fun luminance(c: DoubleArray): Double {
        fun ch(x: Double): Double = (x / 255).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
        return 0.2126 * ch(c[0]) + 0.7152 * ch(c[1]) + 0.0722 * ch(c[2])
    }

    private fun contrast(a: DoubleArray, b: DoubleArray): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    companion object {
        /** Gradle runs unit tests from the module directory. */
        private val RES_DIR = File("src/main/res")

        /** Set by app/build.gradle.kts to the views library's `src/main/res` in the design checkout. */
        private const val LIBRARY_RES_PROPERTY = "consoleViewsRes"
        private const val MIN_CONTRAST = 4.5
        private val TEXT_STYLES = listOf(
            "hero" to ConsoleTokens.Text.hero, "greeting" to ConsoleTokens.Text.greeting, "page" to ConsoleTokens.Text.page,
            "popup" to ConsoleTokens.Text.popup, "section" to ConsoleTokens.Text.section, "heading" to ConsoleTokens.Text.heading,
            "body" to ConsoleTokens.Text.body, "strong" to ConsoleTokens.Text.strong, "small" to ConsoleTokens.Text.small,
            "label" to ConsoleTokens.Text.label, "code" to ConsoleTokens.Text.code,
        )
    }
}
