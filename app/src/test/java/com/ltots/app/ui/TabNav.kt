package com.ltots.app.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction

/**
 * Scrolls the Look page until something matching [what] is there (only the cards on screen are built),
 * unless it already is.
 */
internal fun SemanticsNodeInteractionsProvider.lookFor(what: SemanticsMatcher, idle: (Long) -> Unit) {
    if (onAllNodes(what).fetchSemanticsNodes().isNotEmpty()) return
    for (card in 0..11) {
        onNodeWithTag("look page").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(card) }
        idle(300)
        if (onAllNodes(what).fetchSemanticsNodes().isNotEmpty()) return
    }
    error("not on the Look page: ${what.description}")
}

/**
 * Opens a place in the app the way a person would. The tabs in the bar are Home, Library,
 * Playing, Get and Profile; the EQ opens from the Playing tab (its Equalizer card, or the EQ
 * button on the history it shows while nothing plays), and Look from the switch at the top of
 * the Profile tab. [idle] lets the springs settle.
 */
internal fun SemanticsNodeInteractionsProvider.openPlace(label: String, idle: (Long) -> Unit) {
    fun tapLast(text: String) {
        // The bar comes after the page, so the last clickable "Settings" is the bar's.
        val all = onAllNodes(hasText(text) and hasClickAction())
        val n = all.fetchSemanticsNodes().size
        check(n > 0) { "nothing to tap called $text" }
        all[n - 1].performSemanticsAction(SemanticsActions.OnClick)
        idle(1200)
    }
    fun tapFirst(text: String) {
        onAllNodes(hasText(text) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        idle(1200)
    }
    /** The Look page may have been left scrolled down, away from the switch at its top. */
    fun lookToTop() {
        if (onAllNodesWithTag("look page").fetchSemanticsNodes().isEmpty()) return
        onNodeWithTag("look page").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(0) }
        idle(300)
    }
    when (label) {
        "EQ" -> {
            tapLast("Playing")
            val card = onAllNodes(hasText("Equalizer") and hasClickAction()).fetchSemanticsNodes()
            tapFirst(if (card.isNotEmpty()) "Equalizer" else "EQ")
        }
        // The switch at the top of the Profile tab (it comes before the bar).
        "Look" -> { tapLast("Settings"); lookToTop(); tapFirst("Look") }
        "Profile" -> { tapLast("Settings"); lookToTop(); tapFirst("Profile") }
        // Rooms opens from the switch at the top of the Profile tab, over the tabs.
        "Rooms" -> { tapLast("Settings"); lookToTop(); tapFirst("Rooms") }
        else -> tapLast(label)
    }
}
