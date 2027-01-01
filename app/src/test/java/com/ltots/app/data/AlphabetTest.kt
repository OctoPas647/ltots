package com.ltots.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** English songs first, A to Z; Bulgarian ones at the bottom, А to Я. */
class AlphabetTest {
    private fun sorted(vararg s: String) = Alphabet.sorted(s.toList()) { it }

    @Test fun lettersThenNumbersThenSymbolsThenCyrillic() {
        assertEquals(
            listOf("Afterglow", "zebra", "7 rings", "24K Magic", "1999", "\$ave Dat Money", "(What's the Story)", "夜に駆ける", "Ален мак", "Ягода"),
            sorted("Ягода", "夜に駆ける", "zebra", "Ален мак", "24K Magic", "Afterglow", "1999", "7 rings", "(What's the Story)", "\$ave Dat Money"),
        )
        assertEquals(
            listOf("A", "Z", "#", "#", "#", "&", "&", "&", "А", "Я"),
            sorted("Ягода", "夜に駆ける", "zebra", "Ален мак", "24K Magic", "Afterglow", "1999", "7 rings", "(What's the Story)", "\$ave Dat Money").map(Alphabet::initial),
        )
        assertEquals("numbers by size", listOf("7 rings", "24K Magic", "1999"), sorted("1999", "24K Magic", "7 rings"))
    }

    @Test fun theBulgarianAlphabet() {
        val all = "абвгдежзийклмнопрстуфхцчшщъьюя".map { it.toString() }
        assertEquals(all, Alphabet.sorted(all.shuffled(java.util.Random(3))) { it })
        assertEquals(listOf("Ела", "ёлка", "Ем"), sorted("Ем", "ёлка", "Ела"))
        assertEquals(listOf("Игра", "Йод", "Кой"), sorted("Кой", "Йод", "Игра"))
    }

    @Test fun byTheFirstCharacterAsItsSeen() {
        assertEquals(listOf("École", "Elephant", "Før", "Fox"), sorted("Før", "Fox", "Elephant", "École"))
        assertEquals(
            listOf("E", "&", "&", "&", "#", "Й", "&", "&", "O", "A"),
            listOf("École", "'a", "(Everything) I Do", "🔥 Fire", "99", "йод", "", "!!!", "Øye", "  Afterglow").map(Alphabet::initial),
        )
    }

    @Test fun theIndexFindsEveryLetter() {
        val names = List(50) { "A$it" } + listOf("B") + List(3) { "1$it" } + List(20) { "Я$it" }
        val x = Alphabet.index(names)!!
        assertEquals(listOf("A", "B", "#", "Я"), x.letters)
        assertEquals(listOf(0, 50, 51, 54), x.letters.indices.map(x::firstOf))
        assertEquals(listOf(0, 0, 1, 2, 3, 3), listOf(0, 49, 50, 53, 54, 73).map(x::at))
        // Each has a quarter of the way, however many songs it holds; all the way down is the last song.
        assertEquals(0, x.item(0f)); assertEquals(50, x.item(0.25f)); assertEquals(54, x.item(0.75f)); assertEquals(73, x.item(1f))
        assertTrue((0..100).map { x.item(it / 100f) }.zipWithNext().all { (a, b) -> b >= a })
        assertNull("one letter: nothing to jump to", Alphabet.index(listOf("A", "Ab")))
        assertNotNull(Alphabet.index(listOf("A", "Б")))
    }
}
