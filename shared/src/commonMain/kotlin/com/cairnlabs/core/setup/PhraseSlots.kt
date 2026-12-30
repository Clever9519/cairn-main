package com.cairnlabs.core.setup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.cairnlabs.core.crypto.RecoveryPhrase

/**
 * The twelve slots of the recovery word pad: the words accepted, the slot selected, and what a delete does (P5.2).
 *
 * The words kept are the wordlist's own `String`s. The letters being typed are in [entry]'s array. [clear] drops both;
 * the screen calls it as it leaves.
 */
class PhraseSlots {

    /** The letters being typed into the selected slot. */
    val entry = PhraseEntry()

    private val slots = mutableStateListOf<String?>().apply { repeat(RecoveryPhrase.WORD_COUNT) { add(null) } }

    /** The word in each slot, or null where there is none. */
    val words: List<String?> get() = slots

    /** The selected slot, from 0. */
    var current: Int by mutableIntStateOf(0)
        private set

    /** Every slot holds a word. A word reopened by [delete] does not count until it is accepted again. */
    val allFilled: Boolean get() = slots.all { it != null }

    /** Selects slot [i]. Letters typed and not accepted go, so a word [delete] had reopened leaves its slot empty. */
    fun select(i: Int) {
        current = i
        entry.clear()
    }

    /** Puts [word] in the selected slot, then moves to the next empty one, if any. */
    fun accept(word: String) {
        entry.clear()
        slots[current] = word
        val next = (1..slots.size).map { (current + it) % slots.size }.firstOrNull { slots[it] == null }
        if (next != null) current = next
    }

    /** False only in the first slot, with no word in it and nothing typed. */
    val canDelete: Boolean get() = !entry.isEmpty || slots[current] != null || current > 0

    /**
     * Removes the last letter typed. With none typed, it reopens the selected slot's word without its last letter; if
     * that slot is empty, it goes back one slot and does the same there. It never accepts a word.
     */
    fun delete() {
        if (!entry.isEmpty) {
            entry.removeLast()
            return
        }
        if (slots[current] == null) {
            if (current == 0) return
            current--
        }
        val word = slots[current] ?: return
        slots[current] = null
        entry.reopen(word)
    }

    /** Forgets every word and wipes the letters. */
    fun clear() {
        for (i in slots.indices) slots[i] = null
        entry.clear()
        current = 0
    }

    /** Never prints the words. */
    override fun toString(): String = "PhraseSlots(current=$current)"
}
