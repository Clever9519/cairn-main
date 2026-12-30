package com.cairnlabs.core.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.Bip39EnglishWordlist

/**
 * The letters of one recovery word as they are typed on the app's own keypad
 * (P5.2, spec §14), and the words they could start.
 *
 * Letters go into a fixed [CharArray], wiped on every [clear], never into a
 * `String` this class makes. The suggestions are the wordlist's own `String`
 * instances, as [com.cairnlabs.core.crypto.RecoveryPhrase.words] returns, so
 * suggesting a word makes no new copy of it.
 *
 * Every BIP-39 English word of four or more letters is fixed by its first
 * four, so four letters leave one suggestion. A three-letter word such as
 * "act" also starts longer ones; it sorts first, so it is always offered.
 */
class PhraseEntry {

    private val letters = CharArray(MAX_LETTERS)

    var length: Int = 0
        private set

    /** Changes at every key, so a screen that reads [typed] redraws (P27.3: the letters show in the slot). */
    private var revision by androidx.compose.runtime.mutableIntStateOf(0)

    /** Appends a lowercase letter a–z. Returns false, changing nothing, if no word starts with the result. */
    fun append(letter: Char): Boolean {
        require(letter in 'a'..'z') { "letters a–z only" }
        if (length == MAX_LETTERS) return false
        letters[length] = letter
        length++
        if (firstMatch() < 0) {
            removeLast()
            return false
        }
        revision++
        return true
    }

    /**
     * P33.10b (Owner, iPhone 12, build 13: "let the keyboard function normally ... all letters should be functional"):
     * appends a lowercase letter a–z even when no word starts with the result; then nothing is offered until a letter
     * is deleted. False only when [MAX_LETTERS] are typed. The iPhone's keypad uses it; Android's keeps [append].
     */
    fun appendAny(letter: Char): Boolean {
        require(letter in 'a'..'z') { "letters a–z only" }
        if (length == MAX_LETTERS) return false
        letters[length] = letter
        length++
        revision++
        return true
    }

    /** True when no letter is typed. Reading it redraws at every key. */
    val isEmpty: Boolean get() = revision.let { length == 0 }

    /** Loads all but the last letter of an accepted [word], so that it can be corrected. Letter by letter: no new `String`. */
    fun reopen(word: String) {
        clear()
        length = (word.length - 1).coerceIn(0, MAX_LETTERS)
        for (i in 0 until length) letters[i] = word[i]
        revision++
    }

    fun removeLast() {
        if (length == 0) return
        length--
        letters[length] = '\u0000'
        revision++
    }

    fun clear() {
        letters.fill('\u0000')
        length = 0
        revision++
    }

    /** The letters typed so far, for drawing in the slot (spec §14 accepts what is shown). Reading it redraws at every key. */
    val typed: String
        get() {
            revision // read, so a change redraws
            val n = length
            return buildString { for (i in 0 until n) append(letters[i]) }
        }

    /** P27.3: the list word the typed letters spell in full ("law"), or null. It is also the first of [suggestions]. */
    fun exactMatch(): String? {
        if (length == 0) return null
        val i = firstMatch()
        if (i < 0) return null
        val w = Bip39EnglishWordlist.words[i]
        return if (w.length == length) w else null
    }

    /**
     * P27.3: the word to accept without a tap: the typed letters are a whole list word and no other word starts with
     * them ("zoo", "abandon"; not "law", which "lawn" and "lawsuit" also start). A prefix is never accepted: a word is
     * not filled in before all of it is typed.
     */
    fun autoAcceptable(): String? {
        val w = exactMatch() ?: return null
        val next = Bip39EnglishWordlist.words.getOrNull(firstMatch() + 1)
        return if (next != null && startsWithTyped(next)) null else w
    }

    /** The letter at [i], for drawing what has been typed. */
    fun letterAt(i: Int): Char {
        require(i in 0 until length)
        return letters[i]
    }

    /** The letters that, typed next, still start at least one word. The keypad greys out the rest. */
    fun possibleNextLetters(): Set<Char> {
        val out = mutableSetOf<Char>()
        if (length == MAX_LETTERS) return out
        var i = firstMatch()
        if (i < 0) return out
        val words = Bip39EnglishWordlist.words
        while (i < words.size && startsWithTyped(words[i])) {
            if (words[i].length > length) out += words[i][length]
            i++
        }
        return out
    }

    /** Up to [limit] words starting with what has been typed, in list order. Empty until a letter is typed. */
    fun suggestions(limit: Int = 4): List<String> {
        if (length == 0) return emptyList()
        val words = Bip39EnglishWordlist.words
        var i = firstMatch()
        if (i < 0) return emptyList()
        val out = ArrayList<String>(limit)
        while (i < words.size && out.size < limit && startsWithTyped(words[i])) {
            out += words[i]
            i++
        }
        return out
    }

    /** Never prints the letters. */
    override fun toString(): String = "PhraseEntry(length=$length)"

    /** Index of the first word that starts with the typed letters, or -1. The list is sorted. */
    private fun firstMatch(): Int {
        val words = Bip39EnglishWordlist.words
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (comparePrefix(words[mid]) < 0) lo = mid + 1 else hi = mid
        }
        return if (lo < words.size && startsWithTyped(words[lo])) lo else -1
    }

    /** Compares [word]'s first [length] letters with the typed ones. */
    private fun comparePrefix(word: String): Int {
        for (i in 0 until length) {
            if (i >= word.length) return -1
            val c = word[i].compareTo(letters[i])
            if (c != 0) return c
        }
        return 0
    }

    private fun startsWithTyped(word: String): Boolean = comparePrefix(word) == 0 && word.length >= length

    companion object {
        /** The longest BIP-39 English word has eight letters. */
        const val MAX_LETTERS = 8
    }
}
