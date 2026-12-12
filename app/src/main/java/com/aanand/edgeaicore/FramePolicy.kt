package com.aanand.edgeaicore

/** The three tabs, as the frame sees them. */
enum class Page { SERVER, BACKEND, TOKENS }

/**
 * What changes with the tab on the rail and navigation-panel frames (600 dp and wider), decided in one place and applied by
 * `MainActivity.applyFrame`. The open Server tab has no panel and everything on it is bare or solid (rule book 3.3); Backend and
 * Tokens are reading tabs on a frosted frame.
 */
object FramePolicy {
    /** The rail and the navigation panel are solid on the open Server tab and frosted on the reading tabs (rule book 3.3 rule 9). */
    fun navSolid(page: Page): Boolean = page == Page.SERVER

    /** The header carries no panel behind its words on Server: the dots give way to the tab's name instead. */
    fun headerBare(page: Page): Boolean = page == Page.SERVER

    /**
     * Whether the header shows the status light and word at its right and the tick rule under it: at 1024 dp and wider, on the
     * reading tabs only (on Server the state is the headline, so it is said once). The rail frame's header never does.
     */
    fun headerShowsStatus(computerFrame: Boolean, page: Page): Boolean = computerFrame && page != Page.SERVER
}
