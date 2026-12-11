package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * `drawable/drawing_nothing_yet.xml` is the small dotted drawing for "nothing here yet" (rule book 2.7), made from the design
 * repository's drawing data rather than by hand: the test reads `ConsoleIcons.DeadEndEmpty` and `ConsoleRules` from the compose
 * library's source and checks every circle of the drawable against the dots `ConsoleDottedDrawing` draws (a round-capped stroke
 * with a dash of nearly nothing along each dotted ring, from its right-hand point clockwise, and the solid mark).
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
        val dotted = circles(block.substringAfter("dotted").substringBefore("solid"))
        val solid = circles(block.substringAfter("solid"))
        assertTrue("DeadEndEmpty has no dotted rings", dotted.isNotEmpty())
        fun rule(name: String) = Regex("""$name = ([\d.]+)f""").find(rules)!!.groupValues[1].toDouble()
        val stroke = rule("DEAD_END_STROKE")
        val mark = rule("DEAD_END_MARK_STROKE")
        val dash = rule("DEAD_END_DASH")
        val gap = rule("DEAD_END_DASH_GAP")
        val grid = rule("DEAD_END_GRID")

        val expected = dotted.flatMap { (cx, cy, r) ->
            generateSequence(0) { it + 1 }.takeWhile { it * (dash + gap) < 2 * PI * r }.map { k ->
                val angle = (k * (dash + gap) + dash / 2) / r
                Triple(cx + r * cos(angle), cy + r * sin(angle), stroke / 2)
            }.toList()
        } + solid.map { (cx, cy, r) -> Triple(cx, cy, r + mark / 2) }

        val drawn = Regex("""pathData="M([\d.-]+),([\d.-]+)a([\d.]+),""").findAll(drawable).map { m ->
            val (left, y, r) = m.destructured
            Triple(left.toDouble() + r.toDouble(), y.toDouble(), r.toDouble())
        }.toList()
        assertEquals("number of circles", expected.size, drawn.size)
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
