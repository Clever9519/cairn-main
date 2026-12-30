package com.cairnlabs.core.firstrun

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.RecoveryPhrase
import com.cairnlabs.core.setup.PhraseEntry

/**
 * P33.9: typing the twelve recovery words on the app's own letter keypad on iPhone (restore and the reset), as Android's
 * `TwelveWordEntry` and `PhraseKeypad`, except that every letter types (P33.10b): up to four words are offered, a whole word
 * that no other word starts is taken at once, and the next empty slot comes up.
 *
 * Letters go into [PhraseEntry]'s own array. The words kept are the wordlist's own `String`s, as on Android; Swift
 * draws them and keeps none (iPhone rule 2, approved by Owner 2026-12-21 for this page and the words page only).
 * Main thread. [clear] forgets everything; call it when the page goes.
 */
class TwelveWordModel {
    private val entry = PhraseEntry()
    private val slots = mutableStateListOf<String?>().apply { repeat(RecoveryPhrase.WORD_COUNT) { add(null) } }

    /** The slot being typed into, from 0. */
    var current by mutableIntStateOf(0)
        private set

    val count: Int get() = RecoveryPhrase.WORD_COUNT

    /** Reads every field the SwiftUI keypad draws, for its `KotlinWatch`. */
    fun watched(): Any? {
        slots.toList(); current; entry.typed
        return null
    }

    /** The word in slot [i], or null while it is empty. */
    fun wordAt(i: Int): String? = slots.getOrNull(i)

    /** The letters typed into the current slot so far (read at every key). */
    val typed: String get() = entry.typed

    /** True when the letter [c] (a to z) can come next. */
    fun letterOn(c: Char): Boolean {
        entry.typed // read, so a key redraws
        return c in entry.possibleNextLetters()
    }

    /** Up to four words that start with the letters typed; the first is the whole word when there is one. */
    fun suggestions(): List<String> {
        entry.typed
        return entry.suggestions()
    }

    /** The letters spell a whole word ([suggestions]' first), for the filled chip. */
    fun exact(): String? {
        entry.typed
        return entry.exactMatch()
    }

    /** How many words are offered now (up to four). */
    fun suggestionCount(): Int = suggestions().size

    /** The offered word at [i], to be drawn; null past the end. */
    fun suggestionAt(i: Int): String? = suggestions().getOrNull(i)

    /** The offered word at [i] is the whole word typed (drawn filled). */
    fun isExact(i: Int): Boolean = suggestionAt(i)?.let { it == exact() } ?: false

    /** The offered word at [i] was tapped: Swift passes only the place, never the word. */
    fun takeSuggestion(i: Int) {
        suggestionAt(i)?.let(::take)
    }

    /** Delete has something to do: a letter, the word in the box, or a box before this one. */
    val canDelete: Boolean get() = entry.typed.isNotEmpty() || slots[current] != null || current > 0

    /**
     * A letter key. Every letter types, as on any keyboard (Owner, build 13); letters that start no word offer nothing
     * until deleted. A whole word that no other word starts is taken at once.
     */
    fun letter(c: Char) {
        if (c !in 'a'..'z') return
        if (entry.appendAny(c)) entry.autoAcceptable()?.let(::take)
    }

    /**
     * Delete (Owner, iPhone 12, build 17: it did nothing): the last letter typed; with none, the word in the box; in an
     * empty box, back to the box before, whose word stays until Delete is pressed again.
     */
    fun delete() {
        when {
            entry.length > 0 -> entry.removeLast()
            slots[current] != null -> slots[current] = null
            current > 0 -> current--
        }
    }

    /** One of the offered words was tapped. */
    fun take(word: String) {
        entry.clear()
        slots[current] = word
        val next = (1..count).map { (current + it) % count }.firstOrNull { slots[it] == null }
        if (next != null) current = next
    }

    /** A slot was tapped: it is typed into again from empty letters. */
    fun select(i: Int) {
        if (i !in 0 until count) return
        current = i
        entry.clear()
    }

    val complete: Boolean get() = slots.all { it != null }

    /** The twelve words in order, for the flow; only once [complete]. */
    fun words(): List<String>? = if (complete) slots.map { it!! } else null

    fun clear() {
        for (i in slots.indices) slots[i] = null
        entry.clear()
        current = 0
    }
}
