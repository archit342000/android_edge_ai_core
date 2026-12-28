package com.aanand.edgeaicore

/** The three tabs, as the frame sees them (a model's page is the Models tab's). */
/**
 * [SERVER_READING] is the Server tab with Tests and logs open: a reading screen like the other two. [COURIER] is Courier's page
 * under the Server tab: a reading screen too.
 */
enum class Page { SERVER, SERVER_READING, COURIER, MODELS, TOKENS }

/**
 * What changes with the tab on the rail and navigation-panel frames (600 dp and wider), decided in one place and applied by
 * `MainActivity.applyFrame`. The open Server tab has no panel and everything on it is bare or solid (rule book 3.3); Models and
 * Tokens are reading tabs on a frosted frame.
 */
object FramePolicy {
    /** The rail and the navigation panel are solid on the open Server tab and frosted on the reading tabs (rule book 3.3 rule 9). */
    fun navSolid(page: Page): Boolean = page == Page.SERVER

    /** The header carries no panel behind its words on Server: the dots give way to the tab's name instead. */
    fun headerBare(page: Page): Boolean = page == Page.SERVER

    /** The two widths the Server page's column takes: the open screen's 32rem, or a reading screen's 640 dp. */
    enum class Measure { OPEN_SCREEN, READING }

    /** The Server tab is one column; with Tests and logs open it is a reading screen like every other and takes the reading column (rule book 2.3). */
    fun serverColumnMeasure(reading: Boolean): Measure = if (reading) Measure.READING else Measure.OPEN_SCREEN

    /**
     * The side padding that centres a column of [column] px in a panel [width] px wide: the panel runs the full width of the content
     * (the hand-off's reading screens) and its words are one column, never narrower than the page padding [minInset] (a phone's panel
     * is narrower than the column, so it keeps the page padding).
     */
    fun columnInset(width: Int, column: Int, minInset: Int): Int = maxOf(minInset, (width - column) / 2)

    /**
     * Whether the header shows the status light and word at its right and the tick rule under it: at 1024 dp and wider, on
     * Models and Tokens only (on Server the state is the headline, or the status line of the reading screen, so it is said once).
     * The rail frame's header never does.
     */
    fun headerShowsStatus(computerFrame: Boolean, page: Page): Boolean =
        computerFrame && (page == Page.MODELS || page == Page.TOKENS)

    /**
     * Whether the tick rule shows under the header at 1024 dp and wider: on every reading page. Courier's page has the rule but not the
     * server's light and word (the page has its own state line, so a second word would say two states at once).
     */
    fun headerShowsTickRule(computerFrame: Boolean, page: Page): Boolean =
        computerFrame && (headerShowsStatus(computerFrame, page) || page == Page.COURIER)
}
