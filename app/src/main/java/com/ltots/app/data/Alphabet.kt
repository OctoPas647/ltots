package com.ltots.app.data

import java.text.Normalizer
import java.util.Locale

/**
 * How names are put in order in the Library: A to Z first, then numbers and everything that's neither
 * ("#"), and the Cyrillic ones last, А to Я. Punctuation in front doesn't count, and a letter with an
 * accent goes with the plain one (É with E). The index beside the lists ([index]) follows the same order.
 */
object Alphabet {
    private const val LATIN = 0
    private const val OTHER = 1
    private const val CYRILLIC = 2
    const val SYMBOL = "#"

    /** A name's place. Made once per name: comparing it is cheap. */
    class Key internal constructor(private val part: Int, private val text: String) : Comparable<Key> {
        override fun compareTo(other: Key): Int = if (part != other.part) part.compareTo(other.part) else text.compareTo(other.text)
    }

    private val MARKS = Regex("\\p{Mn}+")

    private fun start(s: String): Int = s.indexOfFirst { it.isLetterOrDigit() }

    /** The first letter as it's listed: Latin without its accent, Cyrillic as it is (Ё with Е); null: neither. */
    private fun letter(c: Char): Char? = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.CYRILLIC -> if (c.uppercaseChar() == 'Ё') 'Е' else c.uppercaseChar()
        Character.UnicodeScript.LATIN -> plain(c.toString()).firstOrNull()?.uppercaseChar()?.takeIf { it in 'A'..'Z' }
        else -> null
    }

    /** Without accents. (The few letters that are no accented ones are named.) */
    private fun plain(s: String): String = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")
        .replace('ø', 'o').replace('Ø', 'O').replace('ł', 'l').replace('Ł', 'L').replace('đ', 'd').replace('Đ', 'D').replace('ı', 'i')
        .replace("æ", "ae").replace("Æ", "AE").replace("œ", "oe").replace("Œ", "OE").replace("ß", "ss")

    fun key(name: String): Key {
        val i = start(name)
        if (i < 0) return Key(OTHER, name)
        val rest = name.substring(i).lowercase(Locale.ROOT)
        val l = letter(name[i]) ?: return Key(OTHER, rest)
        // (Й is a letter of its own, not И with a mark: Cyrillic is compared as it's written.)
        return if (l in 'A'..'Z') Key(LATIN, plain(rest)) else Key(CYRILLIC, rest.replace('ё', 'е'))
    }

    /** The letter a name is found under, or [SYMBOL]. */
    fun initial(name: String): String = start(name).takeIf { it >= 0 }?.let { letter(name[it]) }?.toString() ?: SYMBOL

    fun <T> sorted(items: List<T>, name: (T) -> String): List<T> =
        items.map { key(name(it)) to it }.sortedWith(compareBy { it.first }).map { it.second }

    /** Where each letter begins in a list in this order. */
    class Index(val letters: List<String>, private val first: IntArray, val total: Int) {
        /** Which letter item [i] is under. */
        fun at(i: Int): Int { val p = first.binarySearch(i); return (if (p >= 0) p else -p - 2).coerceIn(0, letters.lastIndex) }
        fun firstOf(letter: Int): Int = first[letter.coerceIn(0, first.lastIndex)]

        /** The item [f] (0..1) of the way down the index: every letter takes the same room, whatever it holds. */
        fun item(f: Float): Int {
            val x = f.coerceIn(0f, 1f) * letters.size
            val l = x.toInt().coerceAtMost(letters.lastIndex)
            val end = if (l < letters.lastIndex) first[l + 1] else total
            return (first[l] + ((x - l) * (end - first[l])).toInt()).coerceIn(0, total - 1)
        }
        fun letterAt(f: Float): Int = (f.coerceIn(0f, 1f) * letters.size).toInt().coerceAtMost(letters.lastIndex)
    }

    /** The index of [names], which are in this order; null when there's nothing to jump between. */
    fun index(names: List<String>): Index? {
        val letters = ArrayList<String>()
        val first = ArrayList<Int>()
        names.forEachIndexed { i, n -> val l = initial(n); if (letters.lastOrNull() != l) { letters += l; first += i } }
        return if (letters.size < 2) null else Index(letters, first.toIntArray(), names.size)
    }
}
