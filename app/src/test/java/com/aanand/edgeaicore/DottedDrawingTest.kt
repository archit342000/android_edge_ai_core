package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * `drawable/drawing_nothing_yet.xml` is the small dotted drawing for "nothing here yet" (rule book 2.7), made from the design
 * repository's drawing data rather than by hand: the test reads `ConsoleIcons.DeadEndEmpty` and `ConsoleRules` from the compose
 * library's source and checks every circle of the drawable against the dots spaced as the library's React `DottedDrawing` spaces
 * them since design PR 33: each dotted ring carries round(length / (dash + gap)) evenly spaced dots, the first half a step in from
 * its right-hand point, running clockwise; every dot, the centre one included, is half the stroke across.
 */
class DottedDrawingTest {

    private val composeDir: File = System.getProperty(COMPOSE_SRC_PROPERTY)?.let(::File)?.takeIf { it.isDirectory }
        ?: error("System property $COMPOSE_SRC_PROPERTY must name the compose library's Kotlin source (set in app/build.gradle.kts)")
    private val drawable = File("src/main/res/drawable/drawing_nothing_yet.xml").readText()

    @Test
    fun everyDotIsWhereTheLibraryDrawsIt() {
        val icons = File(composeDir, "dev/architanand/console/compose/components/ConsoleIcons.kt").readText()
        val rules = File(composeDir, "dev/architanand/console/compose/theme/ConsoleRules.kt").readText()
        val block = icons.substringAfter("val DeadEndEmpty = Drawing(").substringBefore("\n    )")
        val dotted = circles(block)
        val centre = Regex("""Shape\.Dot\(([\d.]+)f, ([\d.]+)f\)""").findAll(block)
            .map { m -> m.destructured.let { (x, y) -> Triple(x.toDouble(), y.toDouble(), 0.0) } }.toList()
        assertTrue("DeadEndEmpty has no dotted rings", dotted.isNotEmpty())
        assertEquals("one centre dot", 1, centre.size)
        fun rule(name: String) = Regex("""$name = ([\d.]+)f""").find(rules)!!.groupValues[1].toDouble()
        val stroke = rule("DEAD_END_STROKE")
        val dash = rule("DEAD_END_DASH")
        val gap = rule("DEAD_END_DASH_GAP")
        val grid = rule("DEAD_END_GRID")

        val expected = dotted.flatMap { (cx, cy, r) ->
            val n = (2 * PI * r / (dash + gap)).roundToInt()
            (0 until n).map { k ->
                val angle = 2 * PI * (k + 0.5) / n
                Triple(cx + r * cos(angle), cy + r * sin(angle), stroke / 2)
            }
        // The centre is one dot (`Shape.Dot`) the size of the others (design PR 33).
        } + centre.map { (cx, cy, _) -> Triple(cx, cy, stroke / 2) }

        val drawn = Regex("""pathData="M([\d.-]+),([\d.-]+)a([\d.]+),""").findAll(drawable).map { m ->
            val (left, y, r) = m.destructured
            Triple(left.toDouble() + r.toDouble(), y.toDouble(), r.toDouble())
        }.toList()
        assertEquals("number of circles", expected.size, drawn.size)
        assertEquals("16 and 8 dots on the rings, one in the centre", 25, drawn.size)
        expected.zip(drawn).forEachIndexed { i, (e, d) ->
            assertEquals("circle $i x", e.first, d.first, TOLERANCE)
            assertEquals("circle $i y", e.second, d.second, TOLERANCE)
            assertEquals("circle $i radius", e.third, d.third, TOLERANCE)
        }
        assertTrue("drawn on the library's grid", drawable.contains("android:viewportWidth=\"${grid.toInt()}\""))
    }

    @Test
    fun itIsTintedTheBlueOfTextAndSizedAsTheRuleSays() {
        assertTrue(drawable.contains("android:tint=\"@color/console_accent_text\""))
        assertTrue(drawable.contains("android:width=\"@dimen/drawing_size\""))
    }

    private fun circles(text: String) = Regex("""Shape\.Circle\(([\d.]+)f, ([\d.]+)f, ([\d.]+)f\)""").findAll(text)
        .map { m -> m.destructured.let { (x, y, r) -> Triple(x.toDouble(), y.toDouble(), r.toDouble()) } }.toList()

    companion object {
        private const val COMPOSE_SRC_PROPERTY = "consoleComposeSrc"
        /** The drawable writes three decimals. */
        private const val TOLERANCE = 0.002
    }
}
